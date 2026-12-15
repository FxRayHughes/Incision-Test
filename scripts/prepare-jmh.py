"""Prepare two identical historical benchmark projects. Never launches Gradle or Paper."""
import hashlib
import io
import json
from pathlib import Path
import subprocess
import sys
import tarfile

repo = Path(__file__).resolve().parents[1]
revision = '8cfa6c08f16974b62956a0d22e4ecf5963f5d83f'
out = Path(sys.argv[1]).resolve()
out.mkdir(exist_ok=False)
archive = subprocess.check_output(['git', 'archive', revision], cwd=repo)
runner = 'src/main/kotlin/top/maplex/incisiontest/JmhPerformanceRunner.kt'
versions = {'before': '6.5.0-960ed04-local-dev', 'after': '6.5.2-6f792e4-local-dev'}
for stage, version in versions.items():
    dest = out / stage
    with tarfile.open(fileobj=io.BytesIO(archive)) as tar:
        tar.extractall(dest, filter='data')
    # Apply precisely the same GC profiling change to both snapshots.
    source = (dest / runner).read_text()
    marker = '.shouldFailOnError(true)'
    assert source.count(marker) == 1
    source = source.replace(marker, marker + '\n                .addProfiler(org.openjdk.jmh.profile.GCProfiler::class.java)')
    (dest / runner).write_text(source)
    for build in ['build.gradle.kts', 'bridge-peer/build.gradle.kts']:
        script = dest / build
        original = script.read_text()
        assert original.count(versions['before']) == 1
        script.write_text(original.replace(versions['before'], version))
    print(f'(cd "{dest}" && ./gradlew build)')
(out / 'fixture.json').write_text(json.dumps(dict(revision=revision, versions=versions,
    runnerSha256=hashlib.sha256(source.encode()).hexdigest()), indent=2))
