# -*- coding: utf-8 -*-
"""下载实时链路依赖（JDK17 / Flink / Kafka / 连接器），支持断点续传式跳过已存在文件"""
import os, sys, time, urllib.request, zipfile, tarfile

ROOT = os.path.join(os.path.dirname(os.path.abspath(__file__)), '..')
DL = os.path.join(ROOT, 'rt', '_dl')
LIB = os.path.join(ROOT, 'rt', 'lib')
os.makedirs(DL, exist_ok=True)
os.makedirs(LIB, exist_ok=True)

ITEMS = [
    ('jdk17.zip',
     'https://github.com/adoptium/temurin17-binaries/releases/download/jdk-17.0.13%2B11/OpenJDK17U-jdk_x64_windows_hotspot_17.0.13_11.zip'),
    ('flink.tgz',
     'https://archive.apache.org/dist/flink/flink-1.20.1/flink-1.20.1-bin-scala_2.12.tgz'),
    ('kafka.tgz',
     'https://archive.apache.org/dist/kafka/3.9.0/kafka_2.13-3.9.0.tgz'),
    ('flink-sql-connector-kafka-3.4.0-1.20.jar',
     'https://repo1.maven.org/maven2/org/apache/flink/flink-sql-connector-kafka/3.4.0-1.20/flink-sql-connector-kafka-3.4.0-1.20.jar'),
    ('flink-sql-connector-mysql-cdc-3.3.0.jar',
     'https://repo1.maven.org/maven2/org/apache/flink/flink-sql-connector-mysql-cdc/3.3.0/flink-sql-connector-mysql-cdc-3.3.0.jar'),
    ('flink-connector-jdbc-3.2.0-1.19.jar',
     'https://repo1.maven.org/maven2/org/apache/flink/flink-connector-jdbc/3.2.0-1.19/flink-connector-jdbc-3.2.0-1.19.jar'),
    ('mysql-connector-j-8.4.0.jar',
     'https://repo1.maven.org/maven2/com/mysql/mysql-connector-j/8.4.0/mysql-connector-j-8.4.0.jar'),
]


def human(n):
    return '%.1f MB' % (n / 1048576.0)


def fetch(name, url):
    dst = os.path.join(DL, name)
    if os.path.exists(dst) and os.path.getsize(dst) > 1024:
        print('[skip] %s (%s)' % (name, human(os.path.getsize(dst))), flush=True)
        return dst
    print('[get ] %s' % name, flush=True)
    t0 = time.time()
    with urllib.request.urlopen(url, timeout=120) as r, open(dst, 'wb') as f:
        total = int(r.headers.get('Content-Length') or 0)
        got = 0
        last = 0
        while True:
            chunk = r.read(1024 * 256)
            if not chunk:
                break
            f.write(chunk)
            got += len(chunk)
            if time.time() - last > 5:
                last = time.time()
                pct = ('%.0f%%' % (100.0 * got / total)) if total else '?'
                print('  %s %s / %s' % (pct, human(got), human(total) if total else '?'), flush=True)
    print('[ok  ] %s in %.0fs' % (name, time.time() - t0), flush=True)
    return dst


def main():
    for name, url in ITEMS:
        try:
            fetch(name, url)
        except Exception as e:
            print('[fail] %s: %s' % (name, e), flush=True)

    # 解压 JDK
    jdk_zip = os.path.join(DL, 'jdk17.zip')
    jdk_dir = os.path.join(ROOT, 'rt', 'jdk17')
    if os.path.exists(jdk_zip) and not os.path.exists(os.path.join(jdk_dir, 'bin', 'java.exe')):
        print('[unzip] jdk17', flush=True)
        os.makedirs(jdk_dir, exist_ok=True)
        with zipfile.ZipFile(jdk_zip) as z:
            z.extractall(jdk_dir)
        subs = [d for d in os.listdir(jdk_dir) if d.startswith('jdk-')]
        if subs:
            print('  extracted:', subs[0], flush=True)

    # 解压 Flink / Kafka
    for arc, target in (('flink.tgz', 'flink'), ('kafka.tgz', 'kafka')):
        src = os.path.join(DL, arc)
        dst = os.path.join(ROOT, 'rt', target)
        if os.path.exists(src) and not os.path.isdir(dst):
            print('[untar] ' + arc, flush=True)
            os.makedirs(dst, exist_ok=True)
            with tarfile.open(src, 'r:gz') as t:
                t.extractall(dst)
            print('  ->', os.listdir(dst), flush=True)

    print('[done] 全部依赖就绪', flush=True)


if __name__ == '__main__':
    main()
