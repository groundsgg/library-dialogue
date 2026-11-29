#!/usr/bin/env python3
"""Verify a version through fresh remote consumers; local review has a distinct marker."""
import argparse
import base64
import contextlib
import hashlib
import io
import json
import os
from pathlib import Path
import re
import shutil
import subprocess
import sys
import time
from urllib.error import HTTPError
from urllib.parse import unquote,urlparse
from urllib.request import Request,HTTPRedirectHandler,build_opener
from check_cli_distribution import check_archive,check_distribution
from verify_public_artifacts import MODULES
from verify_consumer_origins import verify_logs, verify_download_origins
from dialogue_consumer_environment import child_environment, copy_fixture, prepare_resolver_stage, RESOLVER_TASK, run_logged

ROOT=Path(__file__).resolve().parents[1]
REGISTRY='https://maven.pkg.github.com/groundsgg/library-dialogue'

def validate_source(repository,allow_local):
    if repository==REGISTRY:return True
    from dialogue_anonymous import PAGES
    if repository==PAGES:return 'anonymous'
    uri=urlparse(repository)
    if allow_local and uri.scheme=='file' and uri.netloc in ('','localhost') and not uri.query and not uri.fragment and Path(unquote(uri.path)).is_dir():return False
    raise ValueError('UNSUPPORTED_REPOSITORY')

def success_marker(remote):
    if remote == 'anonymous':return 'DIALOGUE_ANONYMOUS_REMOTE_CONSUMERS_OK'
    return 'DIALOGUE_REMOTE_CONSUMERS_OK' if remote else 'DIALOGUE_LOCAL_CONSUMERS_OK'

class OriginScopedRedirectHandler(HTTPRedirectHandler):
    """Authenticate only the original origin; reject a TLS downgrade."""
    def redirect_request(self, request, response, code, message, headers, new_url):
        before=urlparse(request.full_url);after=urlparse(new_url)
        if before.scheme=='https' and after.scheme!='https':raise ValueError('HTTPS_REDIRECT_REQUIRED')
        if after.username or after.password:raise ValueError('REDIRECT_USERINFO_REJECTED')
        redirected=super().redirect_request(request,response,code,message,headers,new_url)
        def origin(uri):return (uri.scheme,uri.hostname,uri.port if uri.port is not None else (443 if uri.scheme=='https' else 80))
        if redirected is not None and origin(before)!=origin(after):redirected.remove_header('Authorization')
        return redirected

def download_artifacts(version,mirror,mode=True,source_commit=None):
    if mode == 'anonymous':
        from dialogue_anonymous import download_release
        return download_release(version,source_commit,mirror)
    if mode is not True:raise ValueError('UNSUPPORTED_DOWNLOAD_MODE')
    user=os.environ.get('GITHUB_ACTOR');token=os.environ.get('GITHUB_TOKEN')
    if not user or not token:raise ValueError('PACKAGE_READ_IDENTITY_REQUIRED')
    auth='Basic '+base64.b64encode((user+':'+token).encode()).decode()
    opener=build_opener(OriginScopedRedirectHandler())
    for module in MODULES:
        folder=mirror/'gg/grounds'/module/version;folder.mkdir(parents=True)
        for suffix in ('.pom','.jar','-sources.jar','-javadoc.jar','.module'):
            filename=module+'-'+version+suffix;url=REGISTRY+'/gg/grounds/'+module+'/'+version+'/'+filename
            for attempt in range(3):
                try:
                    request=Request(url,headers={'Authorization':auth,'User-Agent':'dialogue-release-verifier'})
                    with opener.open(request,timeout=30) as response,(folder/filename).open('wb') as out:
                        size=0
                        while True:
                            block=response.read(65536)
                            if not block:break
                            size+=len(block)
                            if size>64*1024*1024:raise ValueError('REMOTE_ARTIFACT_LIMIT')
                            out.write(block)
                    break
                except HTTPError as error:
                    if attempt==2 or error.code not in (404,429,500,502,503,504):raise ValueError('REMOTE_ARTIFACT_DOWNLOAD_FAILED') from None
                    time.sleep(attempt+1)

def consumer_command(wrapper,folder,repository,version,standalone=False):
    command=[str(wrapper),'-p',str(folder),'--no-daemon','--no-parallel','--max-workers=1','--console=plain','--info','test','run','-PdialogueRepository='+repository,'-PdialogueVersion='+version]
    if standalone:command.extend(['--args=--smoke','installDist'])
    return command


def resolver_command(wrapper,folder,repository,version):
    return [str(wrapper),'-p',str(folder),'--no-daemon','--no-parallel','--max-workers=1','--console=plain','--info',':'+RESOLVER_TASK,'-PdialogueRepository='+repository,'-PdialogueVersion='+version]


def minimal_command(folder,env,mode):
    # Capture the actual JVM: Gradle JavaExec forwards its two streams independently.
    java=str(Path(env['JAVA_HOME'])/'bin/java') if env.get('JAVA_HOME') else shutil.which('java',path=env.get('PATH',''))
    if not java:raise ValueError('JDK25_REQUIRED')
    libraries=sorted((Path(folder)/'build/install/standalone-dialogue-demo/lib').glob('*.jar'))
    if not libraries:raise ValueError('MISSING_STANDALONE_DISTRIBUTION')
    return [java,'-Djava.net.preferIPv4Stack=true','-cp',os.pathsep.join(map(str,libraries)),'example.MinimalDialogueDemo','--'+mode]


def verify(repository,version,cli_zip,work_dir,allow_local=False,fetch_cli=False,source_commit=None):
    mode=validate_source(repository,allow_local)
    anonymous=mode == 'anonymous'
    if not re.fullmatch(r'[0-9]+\.[0-9]+\.[0-9]+(?:-[A-Za-z0-9.-]+)?',version) or (mode and version.upper().endswith('-SNAPSHOT')):raise ValueError('RELEASE_VERSION_REQUIRED')
    if anonymous and (not isinstance(source_commit,str) or not re.fullmatch('[a-f0-9]{40}',source_commit)):raise ValueError('ANONYMOUS_SOURCE_COMMIT_REQUIRED')
    if anonymous and (not fetch_cli or cli_zip is not None):raise ValueError('ANONYMOUS_FETCH_CLI_REQUIRED')
    if not anonymous and (fetch_cli or cli_zip is None):raise ValueError('CLI_ZIP_REQUIRED')
    work_dir=Path(work_dir).resolve()
    if work_dir.exists() and any(work_dir.iterdir()):raise ValueError('WORK_DIR_NOT_EMPTY')
    if not anonymous:check_archive(cli_zip,version)
    work_dir.mkdir(parents=True,exist_ok=True)
    evidence=work_dir/'artifacts';evidence.mkdir()
    # Build anonymous configuration before any network operation; do not mutate operator state.
    base_env=child_environment(work_dir/'homes/bootstrap') if anonymous else os.environ.copy()
    public_manifest=None;http_receipts=[]
    if mode:
        mirror=evidence/'maven'
        downloaded=download_artifacts(version,mirror,mode,source_commit)
        if anonymous:public_manifest,cli_zip,http_receipts=downloaded
    else:mirror=Path(unquote(urlparse(repository).path)).resolve()
    artifact_run=run_logged([sys.executable,str(ROOT/'tools/verify_public_artifacts.py'),'--repository',str(mirror),'--version',version],work_dir/'artifacts.log',cwd=ROOT,env=base_env,check=True)
    manifest=json.loads((mirror.parent/'public-artifacts.json').read_text());modules=manifest['modules']
    if anonymous:
        expected={path.removeprefix('maven/'):value for path,value in public_manifest['files'].items() if not path.endswith('.zip')}
        if manifest['files'] != expected:raise ValueError('ANONYMOUS_ARTIFACT_GATE_IDENTITY')
        (work_dir/'release-manifest.json').write_bytes((mirror/f'_releases/{version}/manifest.json').read_bytes())
    (work_dir/'public-artifacts.json').write_text(json.dumps(manifest,indent=2)+'\n',encoding='utf-8')
    if not anonymous:base_env['GRADLE_USER_HOME']=str(work_dir/'gradle-home')
    consumers=work_dir/'consumers';consumers.mkdir();all_logs=[];resolver_receipts={};resolver_inputs={}
    # Copy only the reviewed wrapper and required demo profile, never properties/init/cache inputs.
    wrapper=work_dir/'gradle/wrapper';wrapper.mkdir(parents=True)
    for filename in ('gradle-wrapper.jar','gradle-wrapper.properties'):shutil.copy2(ROOT/'gradle/wrapper'/filename,wrapper/filename)
    shutil.copy2(ROOT/'gradle/minestom-demo-profile.gradle.kts',work_dir/'gradle/minestom-demo-profile.gradle.kts')
    for filename in ('gradlew','gradlew.bat'):shutil.copy2(ROOT/filename,work_dir/filename)
    fixtures=[('java',ROOT/'fixtures/java-consumer',{'dialogue-core','dialogue-json','dialogue-presentation','dialogue-testkit'}),('kotlin',ROOT/'fixtures/kotlin-consumer',{'dialogue-core','dialogue-json','dialogue-presentation','dialogue-testkit'}),('minestom',ROOT/'fixtures/minestom-consumer',{'dialogue-core','dialogue-presentation','dialogue-minestom'}),('standalone',ROOT/'examples/standalone-minestom',{'dialogue-core','dialogue-presentation','dialogue-minestom'})]
    for name,source,resolved in fixtures:
        folder=consumers/name;copy_fixture(source,folder)
        resolver_input=prepare_resolver_stage(folder)
        env=child_environment(work_dir/('homes/'+name)) if anonymous else base_env
        # Resolve before application/tests; their output can never supply resolver evidence.
        resolve_command=resolver_command(work_dir/'gradlew',folder,repository,version)
        resolver_path=work_dir/(name+'-resolver.log')
        started=time.monotonic()
        result=run_logged(resolve_command,resolver_path,cwd=work_dir,env=env,timeout=900)
        resolver_input.update(command=resolve_command,logFile=resolver_path.name,
                              logSha256=hashlib.sha256(result.stdout.encode('utf-8')).hexdigest(),
                              returnCode=result.returncode,durationSeconds=round(time.monotonic()-started,3))
        resolver_inputs[name]=resolver_input
        (work_dir/(name+'-resolver-inputs.json')).write_text(json.dumps(resolver_input,indent=2)+'\n',encoding='utf-8')
        if result.returncode:raise ValueError('CONSUMER_RESOLVER_FAILED_'+name.upper())
        if anonymous:
            resolver_receipts[name]=[]
            verify_download_origins(result.stdout,version,public_manifest['files'],resolved,resolver_receipts[name])
        command=consumer_command(work_dir/'gradlew',folder,repository,version,name=='standalone')
        result=run_logged(command,work_dir/(name+'.log'),cwd=work_dir,env=env,timeout=900)
        log=result.stdout
        if result.returncode:raise ValueError('CONSUMER_FAILED_'+name.upper())
        required=resolved-{'dialogue-testkit'}
        if name!='standalone':verify_logs([log],modules,required);all_logs.append(log)
        if name=='standalone':
            for entry,extra in (('showcase',['--active-shutdown']),('minimal',[])):
                probe=run_logged([sys.executable,str(ROOT/'tools/minestom_smoke.py'),'--profile','public-26.2','--entry',entry,*extra,'--project-dir',str(folder),'--evidence-dir',str(work_dir/'protocol'),'--artifact-manifest',str(work_dir/'public-artifacts.json')],work_dir/('protocol-'+entry+'.log'),cwd=work_dir,env=env,timeout=120)
                if probe.returncode:raise ValueError('PROTOCOL_PROBE_FAILED_'+entry.upper())
            for minimal_mode in ('smoke','help','invalid'):
                command=minimal_command(folder,env,minimal_mode)
                suffix='' if minimal_mode=='smoke' else '-'+minimal_mode
                minimal_result=run_logged(command,work_dir/('standalone-minimal'+suffix+'.log'),cwd=work_dir,env=env,timeout=90)
                minimal_log=minimal_result.stdout
                if minimal_mode=='invalid':
                    if minimal_result.returncode==0 or 'Unknown argument' not in minimal_log or 'Usage:' not in minimal_log or 'DIALOGUE_MINIMAL_READY' in minimal_log or 'Starting Minestom' in minimal_log:raise ValueError('MINIMAL_INVALID_ARGUMENT_ACCEPTED')
                    continue
                if minimal_result.returncode:raise ValueError('CONSUMER_FAILED_STANDALONE_MINIMAL_'+minimal_mode.upper())
                if minimal_mode=='smoke':
                    if 'DIALOGUE_MINIMAL_SMOKE_OK' not in minimal_log:raise ValueError('MINIMAL_SMOKE_MARKER_MISSING')
                    if 'DIALOGUE_MINIMAL_RESOURCES_CLOSED' not in minimal_log or 'Stopping Minestom server.' not in minimal_log or minimal_log.index('DIALOGUE_MINIMAL_RESOURCES_CLOSED')>minimal_log.index('Stopping Minestom server.'):raise ValueError('MINIMAL_SHUTDOWN_ORDER')
                    verify_logs([minimal_log],modules,required);all_logs.append(minimal_log)
                elif 'Usage:' not in minimal_log or 'DIALOGUE_MINIMAL_READY' in minimal_log or 'Starting Minestom' in minimal_log:raise ValueError('MINIMAL_HELP_STARTED_ENGINE')
        if name in ('java','kotlin'):
            test_log=(folder/'build/test-origins'/(name+'.log')).read_text(encoding='utf-8')
            verify_logs([test_log],modules,{'dialogue-core','dialogue-presentation','dialogue-testkit'});all_logs.append(test_log)
    cli_env=child_environment(work_dir/'homes/cli') if anonymous else base_env
    with contextlib.redirect_stdout(io.StringIO()) as output:
        cli_log=check_distribution(cli_zip,version,ROOT/'examples/headless-dialogue/src/main/resources',work_dir=work_dir/'cli',env=cli_env)
    (work_dir/'cli.log').write_text(output.getvalue(),encoding='utf-8')
    verify_logs([cli_log],modules,{'dialogue-core','dialogue-json','dialogue-cli'});all_logs.append(cli_log)
    checked=verify_logs(all_logs,modules,set(MODULES))
    receipt={'version':version,'repository':repository,'remote':bool(mode),'mode':'anonymous' if anonymous else ('github' if mode else 'local-review'),'modules':{m:modules[m]['sha256'] for m in sorted(checked)},'cliSha256':hashlib.sha256(Path(cli_zip).read_bytes()).hexdigest(),'resolverInputs':resolver_inputs}
    if anonymous:
        receipt.update(sourceCommit=public_manifest['sourceCommit'],tag=public_manifest['tag'],releaseManifestSha256=hashlib.sha256((work_dir/'release-manifest.json').read_bytes()).hexdigest(),httpDownloads=http_receipts,coldGradleDownloads=resolver_receipts,primaryFiles=public_manifest['files'],cliChecksum=public_manifest['cliChecksum'])
    (work_dir/'verification.json').write_text(json.dumps(receipt,indent=2)+'\n',encoding='utf-8')
    print(output.getvalue(),end='');print(success_marker(mode)+' version='+version)
    return receipt


def main():
    p=argparse.ArgumentParser();p.add_argument('--repository',required=True);p.add_argument('--version',required=True);p.add_argument('--cli-zip',type=Path);p.add_argument('--fetch-cli',action='store_true');p.add_argument('--source-commit');p.add_argument('--work-dir',required=True,type=Path);p.add_argument('--allow-local-review',action='store_true');a=p.parse_args()
    try:verify(a.repository,a.version,a.cli_zip,a.work_dir,a.allow_local_review,a.fetch_cli,a.source_commit)
    except (ValueError,OSError,subprocess.SubprocessError) as error:
        print('RELEASE_VERIFICATION_FAILED: '+(str(error) if isinstance(error,ValueError) else type(error).__name__),file=sys.stderr);return 1
    return 0
if __name__=='__main__':sys.exit(main())
