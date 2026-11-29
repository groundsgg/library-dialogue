import importlib.util
from pathlib import Path
import subprocess
import sys
import tempfile
import unittest

ROOT=Path(__file__).resolve().parents[1]
TOOL=ROOT/'tools/verify_dialogue_release.py'

class ReleaseVerifierTests(unittest.TestCase):
 def tool(self):
  self.assertTrue(TOOL.exists(),'release verifier missing')
  spec=importlib.util.spec_from_file_location('releasecheck',TOOL);m=importlib.util.module_from_spec(spec);spec.loader.exec_module(m);return m
 def test_artifactFromWrongRepositoryRejected(self):
  m=self.tool()
  for url in ['https://example.com/maven','http://maven.pkg.github.com/groundsgg/library-dialogue','https://user:token@maven.pkg.github.com/groundsgg/library-dialogue']:
   with self.assertRaises(ValueError):m.validate_source(url,False)
 def test_localReviewNeverClaimsRemoteSuccess(self):
  m=self.tool();self.assertFalse(m.validate_source((ROOT/'.evidence/maven').as_uri(),True))
  with self.assertRaises(ValueError):m.validate_source((ROOT/'.evidence/maven').as_uri(),False)
  self.assertEqual('DIALOGUE_LOCAL_CONSUMERS_OK',m.success_marker(False));self.assertEqual('DIALOGUE_REMOTE_CONSUMERS_OK',m.success_marker(True))
 def test_wrongTagVersionOrMissingAssetRejectsBeforeConsumers(self):
  m=self.tool()
  with tempfile.TemporaryDirectory() as tmp:
   for version,asset in [('0.1.0',ROOT/'dialogue-cli/build/distributions/dialogue-cli-0.1.0-SNAPSHOT.zip'),('0.1.0-SNAPSHOT',Path(tmp)/'missing.zip')]:
    with self.subTest(version=version),self.assertRaises((ValueError,FileNotFoundError)):m.verify((ROOT/'.evidence/maven').as_uri(),version,asset,Path(tmp)/version,True)
 def test_staleCachedVersionCannotSatisfyFreshRun(self):
  m=self.tool()
  with tempfile.TemporaryDirectory() as tmp:
   work=Path(tmp);(work/'cached.jar').write_bytes(b'stale')
   with self.assertRaisesRegex(ValueError,'WORK_DIR_NOT_EMPTY'):m.verify((ROOT/'.evidence/maven').as_uri(),'0.1.0-SNAPSHOT',ROOT/'dialogue-cli/build/distributions/dialogue-cli-0.1.0-SNAPSHOT.zip',work,True)
 def test_missingModuleRejectsBeforeConsumers(self):
  m=self.tool()
  with tempfile.TemporaryDirectory() as tmp:
   import shutil
   repo=Path(tmp)/'maven';shutil.copytree(ROOT/'.evidence/maven',repo);shutil.rmtree(repo/'gg/grounds/dialogue-testkit')
   with self.assertRaises(subprocess.CalledProcessError):m.verify(repo.as_uri(),'0.1.0-SNAPSHOT',ROOT/'dialogue-cli/build/distributions/dialogue-cli-0.1.0-SNAPSHOT.zip',Path(tmp)/'work',True)

 def test_actualLocalRunEmitsOnlyLocalMarker(self):
  with tempfile.TemporaryDirectory(dir=ROOT/'.evidence',prefix='local-release-test-') as temporary:
   result=subprocess.run([sys.executable,str(TOOL),'--repository',(ROOT/'.evidence/maven').as_uri(),'--version','0.1.0-SNAPSHOT','--cli-zip',str(ROOT/'dialogue-cli/build/distributions/dialogue-cli-0.1.0-SNAPSHOT.zip'),'--work-dir',str(Path(temporary)/'fresh'),'--allow-local-review'],cwd=ROOT,capture_output=True,text=True)
   self.assertEqual(0,result.returncode,result.stdout+result.stderr)
   self.assertIn('DIALOGUE_LOCAL_CONSUMERS_OK',result.stdout)
   self.assertIn('CLI_DISTRIBUTION_OK',result.stdout)
   self.assertNotIn('DIALOGUE_REMOTE_CONSUMERS_OK',result.stdout)
   minimal=(Path(temporary)/'fresh/standalone-minimal.log').read_text()
   self.assertIn('DIALOGUE_MINIMAL_SMOKE_OK',minimal)
   self.assertIn('DIALOGUE_MINIMAL_RESOURCES_CLOSED',minimal)
   self.assertLess(minimal.index('DIALOGUE_MINIMAL_RESOURCES_CLOSED'),minimal.index('Stopping Minestom server.'))
   help_log=(Path(temporary)/'fresh/standalone-minimal-help.log').read_text()
   self.assertIn('Usage:',help_log)
   self.assertNotIn('DIALOGUE_MINIMAL_READY',help_log)
   self.assertNotIn('Starting Minestom',help_log)
   invalid_log=(Path(temporary)/'fresh/standalone-minimal-invalid.log').read_text()
   self.assertIn('Unknown argument',invalid_log)
   self.assertIn('Usage:',invalid_log)
   self.assertNotIn('DIALOGUE_MINIMAL_READY',invalid_log)
   self.assertNotIn('Starting Minestom',invalid_log)

class RedirectCredentialRegressions(unittest.TestCase):
 def test_crossOriginRedirectCannotReceivePackageCredential(self):
  import http.server,threading,os,base64
  from unittest.mock import patch
  import verify_dialogue_release as verifier
  received=[];source_auth=[];mode=['cross']
  class Sink(http.server.BaseHTTPRequestHandler):
   def do_GET(self):
    received.append(self.headers.get('Authorization'));self.send_response(200);self.end_headers();self.wfile.write(b'ok')
   def log_message(self,*args):pass
  target=http.server.ThreadingHTTPServer(('127.0.0.1',0),Sink)
  class Source(http.server.BaseHTTPRequestHandler):
   def do_GET(self):
    if self.path=='/same':
     received.append(self.headers.get('Authorization'));self.send_response(200);self.end_headers();self.wfile.write(b'ok');return
    source_auth.append(self.headers.get('Authorization'));self.send_response(302);self.send_header('Location',('http://127.0.0.1:'+str(target.server_port)+'/target') if mode[0]=='cross' else '/same');self.end_headers()
   def log_message(self,*args):pass
  source=http.server.ThreadingHTTPServer(('127.0.0.1',0),Source)
  threads=[threading.Thread(target=server.serve_forever,daemon=True) for server in (source,target)]
  for thread in threads:thread.start()
  try:
   with tempfile.TemporaryDirectory() as temporary,patch.object(verifier,'REGISTRY','http://127.0.0.1:'+str(source.server_port)),patch.dict(os.environ,{'GITHUB_ACTOR':'dummy-user','GITHUB_TOKEN':'DUMMY-ONLY'}):
    verifier.download_artifacts('1.0.0',Path(temporary)/'cross')
    self.assertEqual(6,len(list((Path(temporary)/'cross').rglob('*.module'))))
    self.assertEqual([None]*30,received)
    received.clear();mode[0]='relative';verifier.download_artifacts('1.0.0',Path(temporary)/'same')
    expected='Basic '+base64.b64encode(b'dummy-user:DUMMY-ONLY').decode()
    self.assertEqual([expected]*30,received);self.assertEqual([expected]*60,source_auth)
  finally:
   for server in (source,target):server.shutdown();server.server_close()
   for thread in threads:thread.join(timeout=5)
 def test_httpsRedirectCannotDowngrade(self):
  import verify_dialogue_release as verifier
  from urllib.request import Request
  with self.assertRaisesRegex(ValueError,'HTTPS_REDIRECT_REQUIRED'):verifier.OriginScopedRedirectHandler().redirect_request(Request('https://registry.invalid/artifact'),None,302,'Found',{},'http://registry.invalid/artifact')

class AnonymousOrchestrationRegressions(unittest.TestCase):
 def test_forged_consumer_marker_cannot_replace_cold_download_records(self):
  import os,json,io,contextlib
  from unittest.mock import patch
  import verify_dialogue_release as tool
  from dialogue_anonymous import PAGES
  from prepare_dialogue_pages_test import offline_release
  from prepare_dialogue_pages import immutable_files
  release=offline_release();files=immutable_files(release);calls=[]
  with tempfile.TemporaryDirectory() as temporary:
   root=Path(temporary);work=root/'work'
   def download(version,mirror,mode,source_commit):
    for relative,payload in files.items():
     target=mirror/relative.removeprefix('maven/');target.parent.mkdir(parents=True,exist_ok=True);target.write_bytes(payload)
    return json.loads(files['maven/_releases/2.0.0/manifest.json']),mirror/'gg/grounds/dialogue-cli/2.0.0/dialogue-cli-2.0.0.zip',[]
   def run(command,path,**kwargs):
    calls.append((command,kwargs));env=kwargs['env']
    for name in ('GITHUB_TOKEN','GITHUB_ACTOR','GH_TOKEN','GRADLE_OPTS','JDK_JAVA_OPTIONS','HTTPS_PROXY','ORG_GRADLE_PROJECT_dialogueRepository'):self.assertNotIn(name,env)
    self.assertTrue(env['JAVA_TOOL_OPTIONS'].startswith('-Duser.home="'+str(work)))
    if 'verify_public_artifacts.py' in command[1]:
     public=json.loads(files['maven/_releases/2.0.0/manifest.json'])
     manifest={'version':'2.0.0','files':{p.removeprefix('maven/'):v for p,v in public['files'].items() if not p.endswith('.zip')},'modules':{m:{'sha256':'a'*64} for m in tool.MODULES}}
     (work/'artifacts/public-artifacts.json').write_text(json.dumps(manifest))
     return subprocess.CompletedProcess(command,0,'ARTIFACTS_OK\n')
    return subprocess.CompletedProcess(command,0,'CONSUMER_JAR dialogue-core sha256='+'a'*64+'\nDIALOGUE_ANONYMOUS_REMOTE_CONSUMERS_OK\n')
   output=io.StringIO()
   with patch.object(tool,'download_artifacts',side_effect=download),patch.object(tool,'run_logged',side_effect=run),patch.dict(os.environ,{'GITHUB_TOKEN':'DUMMY','GITHUB_ACTOR':'dummy','GH_TOKEN':'DUMMY','GRADLE_OPTS':'-I /dummy','JDK_JAVA_OPTIONS':'-javaagent:/dummy','HTTPS_PROXY':'http://dummy:dummy@invalid','ORG_GRADLE_PROJECT_dialogueRepository':'file:/dummy'}),contextlib.redirect_stdout(output):
    with self.assertRaisesRegex(ValueError,'MISSING_COLD_DOWNLOAD_ORIGINS'):
     tool.verify(PAGES,'2.0.0',None,work,fetch_cli=True,source_commit='a'*40)
   self.assertEqual('',output.getvalue());self.assertFalse((work/'verification.json').exists())
   self.assertEqual(2,len(calls));self.assertIn('--info',calls[-1][0])
   self.assertNotEqual(calls[0][1]['env']['GRADLE_USER_HOME'],calls[1][1]['env']['GRADLE_USER_HOME'])
   self.assertEqual([],list((work/'homes/java/gradle').iterdir()))

class StandaloneTaskOptionTest(unittest.TestCase):
 def test_smoke_option_belongs_to_run_not_install_task(self):
  import verify_dialogue_release as tool
  command=tool.consumer_command(Path('/wrapper'),Path('/fixture'),'file:/review','0.1.0-SNAPSHOT',True)
  # Gradle binds task-specific options to the last preceding task on the command line.
  before=command[:command.index('--args=--smoke')]
  task=next(value for value in reversed(before) if value in ('test','run','installDist'))
  self.assertEqual('run',task)
  self.assertIn('installDist',command)

class DirectMinimalCaptureTest(unittest.TestCase):
 def test_minimal_modes_capture_the_java_process_and_selected_distribution(self):
  import verify_dialogue_release as tool
  with tempfile.TemporaryDirectory() as temporary:
   root=Path(temporary);libraries=root/'build/install/standalone-dialogue-demo/lib';libraries.mkdir(parents=True)
   for name in ('standalone-dialogue-demo.jar','dialogue-core-2.0.0.jar','minestom-2026.10.07-26.2.jar'):(libraries/name).touch()
   command=tool.minimal_command(root,{'JAVA_HOME':'/selected-jdk','PATH':'/ambient'},'smoke')
   self.assertEqual('/selected-jdk/bin/java',command[0])
   self.assertEqual('example.MinimalDialogueDemo',command[-2])
   self.assertEqual('--smoke',command[-1])
   self.assertEqual(set(map(str,libraries.glob('*.jar'))),set(command[command.index('-cp')+1].split(__import__('os').pathsep)))
   self.assertFalse(any('gradlew' in value for value in command))

class ResolverAttributionBoundaryTest(unittest.TestCase):
 def test_exact_application_download_line_cannot_fill_missing_resolver_evidence(self):
  import os,json,io,contextlib
  from unittest.mock import patch
  import verify_dialogue_release as tool
  from dialogue_anonymous import PAGES
  from prepare_dialogue_pages_test import offline_release
  from prepare_dialogue_pages import immutable_files
  files=immutable_files(offline_release());application_calls=[];resolver_calls=[]
  class ApplicationOutputReached(Exception):pass
  with tempfile.TemporaryDirectory() as temporary:
   work=Path(temporary)/'work'
   def download(version,mirror,mode,source_commit):
    for relative,payload in files.items():
     target=mirror/relative.removeprefix('maven/');target.parent.mkdir(parents=True,exist_ok=True);target.write_bytes(payload)
    return json.loads(files['maven/_releases/2.0.0/manifest.json']),mirror/'gg/grounds/dialogue-cli/2.0.0/dialogue-cli-2.0.0.zip',[]
   def run(command,path,**kwargs):
    if 'verify_public_artifacts.py' in command[1]:
     public=json.loads(files['maven/_releases/2.0.0/manifest.json'])
     manifest={'version':'2.0.0','files':{p.removeprefix('maven/'):v for p,v in public['files'].items() if not p.endswith('.zip')},'modules':{m:{'sha256':'a'*64} for m in tool.MODULES}}
     (work/'artifacts/public-artifacts.json').write_text(json.dumps(manifest))
     return subprocess.CompletedProcess(command,0,'ARTIFACTS_OK\n')
    if ':verifyDialogueResolverInputs' in command:
     resolver_calls.append(command)
     Path(path).write_text('BUILD SUCCESSFUL but no SDK downloads\n')
     return subprocess.CompletedProcess(command,0,'BUILD SUCCESSFUL but no SDK downloads\n')
    application_calls.append(command)
    forged=''.join('Downloading '+PAGES+'gg/grounds/'+module+'/2.0.0/'+module+'-2.0.0.jar to /cold/gradle_download1bin\n' for module in ('dialogue-core','dialogue-json','dialogue-presentation','dialogue-testkit'))
    return subprocess.CompletedProcess(command,0,forged)
   def loaded(*args):raise ApplicationOutputReached('application output reached loaded-byte stage after forged origin evidence')
   with patch.object(tool,'download_artifacts',side_effect=download),patch.object(tool,'run_logged',side_effect=run),patch.object(tool,'verify_logs',side_effect=loaded),contextlib.redirect_stdout(io.StringIO()):
    with self.assertRaisesRegex(ValueError,'MISSING_COLD_DOWNLOAD_ORIGINS'):
     tool.verify(PAGES,'2.0.0',None,work,fetch_cli=True,source_commit='a'*40)
   self.assertEqual([],application_calls)
   self.assertEqual(1,len(resolver_calls))
   self.assertFalse((work/'verification.json').exists())

 def test_owned_resolver_task_only_changes_copied_build_and_records_input_identity(self):
  import hashlib
  from dialogue_consumer_environment import copy_fixture, prepare_resolver_stage, RESOLVER_TASK, RESOLVER_INSTRUMENTATION
  import verify_dialogue_release as tool
  with tempfile.TemporaryDirectory() as temporary:
   source=ROOT/'fixtures/java-consumer';folder=Path(temporary)/'fixture'
   original=(source/'build.gradle.kts').read_bytes();settings=(source/'settings.gradle.kts').read_bytes()
   copy_fixture(source,folder);record=prepare_resolver_stage(folder)
   self.assertEqual(original,(source/'build.gradle.kts').read_bytes())
   self.assertEqual(settings,(folder/'settings.gradle.kts').read_bytes())
   self.assertEqual(original+RESOLVER_INSTRUMENTATION.encode(),(folder/'build.gradle.kts').read_bytes())
   self.assertEqual(hashlib.sha256(original).hexdigest(),record['originalBuildSha256'])
   self.assertEqual(hashlib.sha256(RESOLVER_INSTRUMENTATION.encode()).hexdigest(),record['instrumentationSha256'])
   command=tool.resolver_command(Path('/wrapper'),folder,'file:/review','0.1.0-SNAPSHOT')
   self.assertIn(':'+RESOLVER_TASK,command)
   for task in ('test','run','installDist','classes','compileJava'):self.assertNotIn(task,command)
   with self.assertRaisesRegex(ValueError,'RESOLVER_TASK_ALREADY_PRESENT'):prepare_resolver_stage(folder)
