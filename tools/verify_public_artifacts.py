#!/usr/bin/env python3
"""Verify the actual Maven publications, not project class directories."""
import argparse
import re
import hashlib
import json
import os
import pathlib
import shutil
import struct
import subprocess
import sys
import xml.etree.ElementTree as ET
import zipfile
import zlib

MODULES = ('dialogue-core', 'dialogue-json', 'dialogue-presentation', 'dialogue-minestom', 'dialogue-testkit', 'dialogue-cli')
EXPECTED = {
    'dialogue-testkit': {'gg.grounds:dialogue-core', 'gg.grounds:dialogue-presentation', 'org.jetbrains.kotlin:kotlin-stdlib'},
    'dialogue-cli': {'gg.grounds:dialogue-core', 'gg.grounds:dialogue-json', 'com.google.code.gson:gson', 'org.jetbrains.kotlin:kotlin-stdlib'},
    'dialogue-core': {'org.jetbrains.kotlin:kotlin-stdlib'},
    'dialogue-json': {'gg.grounds:dialogue-core', 'com.google.code.gson:gson', 'org.jetbrains.kotlin:kotlin-stdlib'},
    'dialogue-presentation': {'gg.grounds:dialogue-core', 'org.jetbrains.kotlin:kotlin-stdlib'},
    'dialogue-minestom': {'gg.grounds:dialogue-core', 'gg.grounds:dialogue-presentation', 'com.google.code.gson:gson', 'org.jetbrains.kotlin:kotlin-stdlib'},
}
NS = {'m': 'http://maven.apache.org/POM/4.0.0'}


def require(condition, code, message):
    if not condition:
        raise ValueError(f'{code}: {message}')


def artifact(directory, module, version, extension, classifier=''):
    value = version
    metadata = directory / 'maven-metadata.xml'
    if version.endswith('-SNAPSHOT') and metadata.exists():
        candidates = [n for n in ET.parse(metadata).getroot().findall('./versioning/snapshotVersions/snapshotVersion')
                      if n.findtext('extension') == extension and n.findtext('classifier', '') == classifier]
        require(candidates, 'METADATA_MISSING', f'{module} {extension} {classifier}')
        value = max(candidates, key=lambda n: n.findtext('updated', '')).findtext('value')
    portable_filename(value, 'METADATA_VERSION')
    if version.endswith('-SNAPSHOT'):
        require(value == version or re.fullmatch(re.escape(version[:-9]) + r'-[0-9]{8}\.[0-9]{6}-[0-9]+', value),
                'METADATA_VERSION', module)
    suffix = '-' + classifier if classifier else ''
    path = directory / f'{module}-{value}{suffix}.{extension}'
    require(path.is_file(), 'ARTIFACT_MISSING', str(path))
    require(not path.is_symlink() and path.resolve().parent == directory.resolve(),
            'NONPORTABLE_PUBLICATION', str(path))
    return path


def portable_filename(value, code='MODULE_FILE_PATH'):
    require(isinstance(value, str) and re.fullmatch(r'[A-Za-z0-9][A-Za-z0-9._-]*', value)
            and '..' not in value, code, repr(value))
    return value


def file_record(path):
    payload = path.read_bytes()
    return {'size': len(payload), 'sha256': hashlib.sha256(payload).hexdigest(),
            'sha512': hashlib.sha512(payload).hexdigest()}


def publication_files(directory, module, version):
    return {suffix: artifact(directory, module, version, extension, classifier)
            for suffix, extension, classifier in (
                ('.pom', 'pom', ''), ('.jar', 'jar', ''),
                ('-sources.jar', 'jar', 'sources'), ('-javadoc.jar', 'jar', 'javadoc'),
                ('.module', 'module', ''))}


def check_archive(path, module, source=False, javadoc=False):
    try:
        with zipfile.ZipFile(path) as archive:
            names = archive.namelist()
            require(len(names) == len(set(names)), 'ARCHIVE_INVALID', path.name)
            require(archive.testzip() is None, 'ARCHIVE_INVALID', path.name)
            require(all(not name.startswith('/') and '\\' not in name
                        and '..' not in pathlib.PurePosixPath(name).parts for name in names),
                    'ARCHIVE_INVALID', path.name)
            if source:
                require(any(name.endswith(('.kt', '.java')) for name in names), 'SOURCE_CONTENT', module)
            elif javadoc:
                require('index.html' in names, 'JAVADOC_CONTENT', module)
    except (zipfile.BadZipFile, zlib.error, RuntimeError, EOFError) as error:
        raise ValueError(f'ARCHIVE_INVALID: {path.name}') from error


def check_module_metadata(path, module, version, files, pom_versions, compile_dependencies, managed_versions):
    try:
        metadata = json.loads(path.read_text())
    except (ValueError, UnicodeError) as error:
        raise ValueError(f'MODULE_METADATA: {module}') from error
    require(isinstance(metadata, dict) and metadata.get('formatVersion') == '1.1',
            'MODULE_METADATA', module)
    component = metadata.get('component')
    require(isinstance(component, dict)
            and set(component) <= {'group', 'module', 'version', 'attributes'}
            and (component.get('group'), component.get('module'), component.get('version'))
            == ('gg.grounds', module, version), 'MODULE_COORDINATES', module)
    variants = metadata.get('variants')
    required = {'apiElements': '.jar', 'runtimeElements': '.jar',
                'sourcesElements': '-sources.jar', 'javadocElements': '-javadoc.jar'}
    require(isinstance(variants, list) and len(variants) == len(required)
            and all(isinstance(v, dict) and isinstance(v.get('name'), str) for v in variants)
            and {v['name'] for v in variants} == set(required), 'MODULE_VARIANTS', module)
    for variant in variants:
        require('available-at' not in variant, 'MODULE_VARIANTS', module)
        attributes = variant.get('attributes')
        library = variant['name'] in ('apiElements', 'runtimeElements')
        expected_attributes = {
            'org.gradle.category': 'library' if library else 'documentation',
            'org.gradle.dependency.bundling': 'external',
            'org.gradle.usage': 'java-api' if variant['name'] == 'apiElements' else 'java-runtime',
        }
        if library:
            expected_attributes.update({'org.gradle.jvm.environment': 'standard-jvm',
                                        'org.gradle.jvm.version': 25,
                                        'org.gradle.libraryelements': 'jar',
                                        'org.jetbrains.kotlin.platform.type': 'jvm'})
        else:
            expected_attributes['org.gradle.docstype'] = (
                'sources' if variant['name'] == 'sourcesElements' else 'javadoc')
        require(isinstance(attributes, dict)
                and all(isinstance(key, str) and type(value) in (str, int, bool)
                        for key, value in attributes.items())
                and all(attributes.get(key) == value for key, value in expected_attributes.items()),
                'MODULE_VARIANT_ATTRIBUTES', f'{module}: {variant["name"]}')
        entries = variant.get('files')
        require(isinstance(entries, list) and len(entries) == 1 and isinstance(entries[0], dict),
                'MODULE_VARIANTS', module)
        entry = entries[0]
        target = files[required[variant['name']]]
        expected_name = f'{module}-{version}{required[variant["name"]]}'
        name = portable_filename(entry.get('name'))
        url = portable_filename(entry.get('url'))
        # Gradle emits logical SNAPSHOT names even in timestamped Maven metadata.
        # Only this exact known alias can resolve via Maven's snapshot selection.
        require(name == url and name in (expected_name, target.name), 'MODULE_FILE_PATH', module)
        payload = target.read_bytes()
        require(type(entry.get('size')) is int and entry['size'] == len(payload),
                'MODULE_FILE_SIZE', target.name)
        require('sha256' in entry and 'sha512' in entry, 'MODULE_FILE_HASH', target.name)
        for algorithm in ('md5', 'sha1', 'sha256', 'sha512'):
            if algorithm in entry:
                require(entry[algorithm] == hashlib.new(algorithm, payload).hexdigest(),
                        'MODULE_FILE_HASH', f'{target.name}: {algorithm}')
        constraints = variant.get('dependencyConstraints', [])
        dependencies = variant.get('dependencies', [])
        require(isinstance(constraints, list) and isinstance(dependencies, list),
                'MODULE_DEPENDENCIES', module)
        pinned = {}
        for entries, constraint in ((constraints, True), (dependencies, False)):
            seen = set()
            for dependency in entries:
                require(isinstance(dependency, dict) and isinstance(dependency.get('group'), str)
                        and isinstance(dependency.get('module'), str), 'MODULE_DEPENDENCIES', module)
                coordinate = dependency['group'] + ':' + dependency['module']
                require(coordinate in pom_versions, 'MODULE_DEPENDENCIES', f'{module}: {coordinate}')
                require(coordinate not in seen, 'DEPENDENCY_VERSION', f'{module}: {coordinate}')
                seen.add(coordinate)
                if constraint or 'version' in dependency:
                    pin = dependency.get('version')
                    expected_version = pom_versions[coordinate]
                    require(expected_version is not None and isinstance(pin, dict) and set(pin) == {'requires'}
                            and pin['requires'] == expected_version,
                            'DEPENDENCY_VERSION', f'{module}: {coordinate}')
                    if constraint:
                        require(pin['requires'] == managed_versions.get(coordinate),
                                'DEPENDENCY_VERSION', f'{module}: {coordinate}')
                        pinned[coordinate] = pin['requires']
                else:
                    require(pinned.get(coordinate) == pom_versions[coordinate],
                            'DEPENDENCY_VERSION', f'{module}: {coordinate}')
        if variant['name'] == 'apiElements':
            require(seen == compile_dependencies, 'MODULE_DEPENDENCIES', f'{module}: apiElements')
        elif variant['name'] == 'runtimeElements':
            require(seen == set(pom_versions), 'MODULE_DEPENDENCIES', f'{module}: runtimeElements')


def public_api_lines(output):
    # Verbose javap exposes JVM member flags so synthetic compiler bridges do not
    # count as Java-callable API. Reserved implementation packages are not supported API.
    declaration = re.compile(r'^(?:public|protected) (?:[\w-]+ )*(?:class|interface|enum|record) ([\w.$]+)')
    member = re.compile(r'(?m)^  (?:public|protected) [^\n]+;\n'
                        r'    descriptor: [^\n]+\n    flags: [^\n]+')
    enum_entries = re.compile(r'  public static kotlin\.enums\.EnumEntries<[\w.$]+> getEntries\(\);')
    for block in output.split('Classfile '):
        header = next((line for line in block.splitlines() if declaration.match(line)), None)
        if header is None:
            continue
        if 'internal' in declaration.match(header).group(1).split('.')[:-1]:
            continue
        yield header
        for entry in member.finditer(block):
            signature, _, flags = entry.group().splitlines()
            if 'ACC_SYNTHETIC' not in flags and not enum_entries.fullmatch(signature):
                yield signature


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument('--repository', type=pathlib.Path, default=pathlib.Path('.evidence/maven'))
    parser.add_argument('--version', default='0.1.0-SNAPSHOT')
    args = parser.parse_args()
    java_home = os.environ.get('JAVA_HOME')
    javap = str(pathlib.Path(java_home) / 'bin/javap') if java_home else shutil.which('javap')
    require(javap, 'JDK_REQUIRED', 'Set JAVA_HOME to JDK 25')
    require(re.fullmatch(r'[0-9]+\.[0-9]+\.[0-9]+(?:-[A-Za-z0-9.-]+)?', args.version),
            'PUBLICATION_VERSION', args.version)
    publications = {}
    inventory = {}
    for module in MODULES:
        directory = args.repository / 'gg/grounds' / module / args.version
        require(directory.resolve().is_relative_to(args.repository.resolve()),
                'NONPORTABLE_PUBLICATION', module)
        files = publication_files(directory, module, args.version)
        pom = files['.pom']
        root = ET.parse(pom).getroot()
        require(not any(n.tag.endswith('systemPath') or (n.text and ('file:' in n.text or '/home/' in n.text or 'C:\\' in n.text)) for n in root.iter()), 'NONPORTABLE_PUBLICATION', module)
        dependencies = {f'{d.findtext("m:groupId", namespaces=NS)}:{d.findtext("m:artifactId", namespaces=NS)}'
                        for d in root.findall('m:dependencies/m:dependency', NS)}
        require(dependencies == EXPECTED[module], 'POM_DEPENDENCIES', f'{module}: {dependencies}')
        require(root.findtext('m:groupId', namespaces=NS) == 'gg.grounds'
                and root.findtext('m:artifactId', namespaces=NS) == module, 'POM_COORDINATES', module)
        require(root.findtext('m:version', namespaces=NS) == args.version, 'POM_VERSION', module)
        managed_versions = {}
        for dependency in root.findall('m:dependencyManagement/m:dependencies/m:dependency', NS):
            group = dependency.findtext('m:groupId', namespaces=NS)
            coordinate = f'{group}:{dependency.findtext("m:artifactId", namespaces=NS)}'
            version = dependency.findtext('m:version', namespaces=NS)
            require(coordinate in EXPECTED[module] and coordinate not in managed_versions
                    and isinstance(version, str) and bool(version)
                    and (group != 'gg.grounds' or version == args.version),
                    'DEPENDENCY_VERSION', f'{module}: {coordinate}')
            managed_versions[coordinate] = version
        pom_versions = {}
        compile_dependencies = set()
        for dependency in root.findall('m:dependencies/m:dependency', NS):
            group = dependency.findtext('m:groupId', namespaces=NS)
            coordinate = group + ':' + dependency.findtext('m:artifactId', namespaces=NS)
            version = dependency.findtext('m:version', namespaces=NS) or managed_versions.get(coordinate)
            require(coordinate not in pom_versions and isinstance(version, str) and bool(version),
                    'DEPENDENCY_VERSION', f'{module}: {coordinate}')
            require(group != 'gg.grounds' or version == args.version,
                    'DEPENDENCY_VERSION', f'{module}: {coordinate}')
            pom_versions[coordinate] = version
            if dependency.findtext('m:scope', 'compile', namespaces=NS) == 'compile':
                compile_dependencies.add(coordinate)
        check_module_metadata(files['.module'], module, args.version, files, pom_versions,
                              compile_dependencies, managed_versions)
        require(root.findtext('m:licenses/m:license/m:name', namespaces=NS) == 'MIT License', 'LICENSE_METADATA', module)
        jar = files['.jar']
        check_archive(files['-sources.jar'], module, source=True)
        check_archive(files['-javadoc.jar'], module, javadoc=True)
        check_archive(jar, module)
        with zipfile.ZipFile(jar) as archive:
            require('META-INF/LICENSE' in archive.namelist() and 'META-INF/NOTICE' in archive.namelist(), 'LICENSE_FILES', module)
            classes = []
            for name in archive.namelist():
                if not name.endswith('.class'):
                    continue
                data = archive.read(name)
                require(struct.unpack('>H', data[6:8])[0] == 69, 'BYTECODE_TARGET', name)
                forbidden = [b'gg/grounds/scene',b'gg/grounds/npc',b'gg/grounds/runtime',b'probe/',b'java/awt',b'org/junit',b'org/mockito',b'org/assertj']
                if module not in ('dialogue-json','dialogue-minestom','dialogue-cli'):forbidden.append(b'com/google/gson')
                if module != 'dialogue-minestom':forbidden.append(b'net/minestom')
                for reference in forbidden:
                    require(reference not in data, 'FORBIDDEN_CLASS_REFERENCE', f'{module}: {name} {reference!r}')
                classes.append(name[:-6].replace('/', '.'))
            if module == 'dialogue-presentation':
                require('default-theme/FONT-LICENSE.txt' in archive.namelist(), 'FONT_LICENSE', module)
                require('default-theme/metrics.properties' in archive.namelist(), 'FONT_METRICS', module)
            if module == 'dialogue-minestom':
                for profile in ('public-26.2','grounds-26.3'):
                    base = 'default-minecraft/'+profile+'/'
                    manifest = json.loads(archive.read(base+'manifest.json'))
                    require(manifest['profile']==profile, 'FONT_PROFILE', profile)
                    require('assets/dialogue/font-source/font-license.txt' in manifest['files'], 'FONT_LICENSE', profile)
                    total=0
                    for path, digest in manifest['files'].items():
                        require(path.startswith('assets/dialogue/') and '..' not in path, 'ASSET_PATH', path)
                        payload=archive.read(base+path);total+=len(payload)
                        require(hashlib.sha256(payload).hexdigest()==digest,'ASSET_HASH',path)
                    require(total<=32*1024*1024,'ASSET_LIMIT',profile)
                    canonical=json.dumps({'profile':profile,'files':manifest['files'],'glyphs':manifest['glyphs']},sort_keys=True,ensure_ascii=False,separators=(',',':')).encode()
                    require(hashlib.sha256(canonical).hexdigest()==manifest['pin'],'FONT_PIN',profile)
        for path in files.values():
            inventory[path.relative_to(args.repository).as_posix()] = file_record(path)
        publications[module] = {'jar': jar.relative_to(args.repository).as_posix(), 'sha256': hashlib.sha256(jar.read_bytes()).hexdigest(), 'pom': pom.relative_to(args.repository).as_posix(), 'pomSha256': hashlib.sha256(pom.read_bytes()).hexdigest(), 'classes': classes}
    classpath = os.pathsep.join(str(args.repository / item['jar']) for item in publications.values())
    for module, item in publications.items():
        result = subprocess.run([javap, '-protected', '-v', '-classpath', classpath, *item['classes']], capture_output=True, text=True)
        require(result.returncode == 0, 'API_INSPECTION', result.stderr)
        api = '\n'.join(public_api_lines(result.stdout))
        forbidden_types=['com.google.gson','kotlin.','gg.grounds.scene','gg.grounds.npc','gg.grounds.runtime','java.awt']
        if module!='dialogue-minestom':forbidden_types.append('net.minestom')
        for forbidden in forbidden_types:
            require(forbidden not in api, 'EXPOSED_PUBLIC_TYPE', f'{module}: {forbidden}')
        print(f'PUBLIC_ARTIFACT {module} {args.version} sha256={item["sha256"]}')
    output = args.repository.parent / 'public-artifacts.json'
    output.write_text(json.dumps({'version': args.version, 'modules': publications, 'files': inventory}, indent=2) + '\n')
    print('PUBLIC_ARTIFACTS_OK')


if __name__ == '__main__':
    try:
        main()
    except (ValueError, OSError, ET.ParseError, zipfile.BadZipFile) as error:
        print(str(error), file=sys.stderr)
        sys.exit(1)
