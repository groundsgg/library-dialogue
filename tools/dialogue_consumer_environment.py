"""Independent SDK consumer inputs and child-only anonymous toolchain homes."""
import hashlib
import os
from pathlib import Path
import re
import shutil
import subprocess

# No credential, proxy, Java/Gradle option, shell-startup or Python injection inputs.
TOOLCHAIN_ENV = {'PATH', 'JAVA_HOME', 'SYSTEMROOT', 'WINDIR', 'COMSPEC', 'PATHEXT',
                 'SYSTEMDRIVE', 'NUMBER_OF_PROCESSORS', 'LANG', 'LC_ALL', 'TZ'}
EXCLUDED = ('build', '.gradle', '.kotlin', '.git', '__pycache__', 'gradle.properties',
            'init.gradle', 'init.gradle.kts', 'init.d', '*.local', '*.credentials')


def child_environment(root, ambient=None):
    root = Path(root).resolve()
    if any(ord(char) < 32 or ord(char) == 127 or char == '"' for char in str(root)):
        raise ValueError('CHILD_HOME_PATH')
    if root.exists():
        raise ValueError('CHILD_HOME_EXISTS')
    user, gradle, temporary = root/'user', root/'gradle', root/'tmp'
    for path in (user, gradle, temporary):
        path.mkdir(parents=True)
    env = {key: value for key, value in (os.environ if ambient is None else ambient).items()
           if key.upper() in TOOLCHAIN_ENV}
    if os.name != 'nt':
        env.update(LANG='C.UTF-8', LC_ALL='C.UTF-8')
    env.update(HOME=str(user), USERPROFILE=str(user), GRADLE_USER_HOME=str(gradle),
               JAVA_TOOL_OPTIONS='-Duser.home="'+str(user)+'"', TMPDIR=str(temporary),
               TEMP=str(temporary), TMP=str(temporary), XDG_CONFIG_HOME=str(user/'.config'),
               XDG_CACHE_HOME=str(user/'.cache'), APPDATA=str(user/'AppData/Roaming'),
               LOCALAPPDATA=str(user/'AppData/Local'))
    return env


def copy_fixture(source, target):
    source = Path(source)
    for path in source.rglob('*'):
        if any(part in ('build', '.gradle', '.kotlin', '.git') for part in path.relative_to(source).parts):
            continue
        if path.is_symlink():
            raise ValueError('CONSUMER_SYMLINK')
    shutil.copytree(source, target, ignore=shutil.ignore_patterns(*EXCLUDED))


def validate_fixture(folder):
    """Check the SDK-specific exclusive repository scripts before execution."""
    folder = Path(folder)
    build = (folder/'build.gradle.kts').read_text()
    settings = (folder/'settings.gradle.kts').read_text()
    scripts = build+'\n'+settings
    forbidden = r'mavenLocal\s*\(|includeBuild\s*\(|dependencySubstitution|flatDir\s*\{|ivy\s*\{|maven\s*\(|project\s*\(|Downloading\s+https?://'
    if re.search(forbidden, scripts) or 'exclusiveContent {' not in build or 'mavenCentral()' not in build:
        raise ValueError('CONSUMER_REPOSITORY_POLICY')
    if len(re.findall(r'\bmaven\s*\{', build)) != 1 or len(re.findall(r'\brepositories\s*\{', scripts)) != 1:
        raise ValueError('CONSUMER_REPOSITORY_POLICY')
    if 'url = uri(providers.gradleProperty("dialogueRepository").get())' not in build:
        raise ValueError('CONSUMER_REPOSITORY_POLICY')
    urls = re.findall(r'https?://[^"\s]+', scripts)
    if urls != ['https://maven.pkg.github.com/groundsgg/library-dialogue']:
        raise ValueError('CONSUMER_REPOSITORY_POLICY')
    if 'includeGroupByRegex("gg\\\\.grounds")' not in build:
        expected = {'dialogue-core', 'dialogue-json', 'dialogue-presentation', 'dialogue-testkit'}
        selected = set(re.findall(r'includeModule\("gg.grounds", "([a-z-]+)"\)', build))
        if selected != expected:
            raise ValueError('CONSUMER_REPOSITORY_POLICY')
    if settings.strip() not in ('rootProject.name = "dialogue-java-consumer"',
                                'rootProject.name = "dialogue-kotlin-consumer"',
                                'rootProject.name = "dialogue-minestom-consumer"',
                                'rootProject.name = "standalone-dialogue-demo"'):
        raise ValueError('CONSUMER_REPOSITORY_POLICY')


RESOLVER_TASK = 'verifyDialogueResolverInputs'
RESOLVER_INSTRUMENTATION = """

// Verifier-owned resolution boundary: no compilation, tests or application tasks.
tasks.register("verifyDialogueResolverInputs") {
    doLast {
        listOf("compileClasspath", "runtimeClasspath", "testCompileClasspath", "testRuntimeClasspath")
            .forEach { name -> configurations.getByName(name).resolve() }
    }
}
"""


def prepare_resolver_stage(folder):
    """Instrument only the copied, validated SDK fixture, retaining exact input identity."""
    folder = Path(folder)
    build = folder/'build.gradle.kts'
    original = build.read_bytes()
    if RESOLVER_TASK.encode() in original:
        raise ValueError('RESOLVER_TASK_ALREADY_PRESENT')
    validate_fixture(folder)
    instrumentation = RESOLVER_INSTRUMENTATION.encode('utf-8')
    instrumented = original+instrumentation
    build.write_bytes(instrumented)
    return {'task': RESOLVER_TASK, 'originalBuildSha256': hashlib.sha256(original).hexdigest(),
            'settingsSha256': hashlib.sha256((folder/'settings.gradle.kts').read_bytes()).hexdigest(),
            'instrumentationSha256': hashlib.sha256(instrumentation).hexdigest(),
            'instrumentedBuildSha256': hashlib.sha256(instrumented).hexdigest(),
            'configurations': ['compileClasspath', 'runtimeClasspath', 'testCompileClasspath', 'testRuntimeClasspath']}


def run_logged(command, log_path, **kwargs):
    # Merge at process execution: concatenating stdout/stderr loses lifecycle order.
    result = subprocess.run(command, stdout=subprocess.PIPE, stderr=subprocess.STDOUT,
                            text=True, encoding='utf-8', **kwargs)
    Path(log_path).write_text(result.stdout, encoding='utf-8')
    return result
