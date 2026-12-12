# -*- coding: utf-8 -*-
"""
Flink SQL 作业提交助手
======================
Flink 1.20 没有 Windows 启动脚本，这里直接拼 java 命令提交 SQL 文件。

用法：python rt/submit_sql.py rt/flink/02_kafka_window.sql
"""
import os, subprocess, sys

FLINK_HOME = os.environ.get('FLINK_HOME', r'C:\rt\flink')
JAVA = os.environ.get('JAVA_HOME_17', r'C:\00x_app\environment\jdk-17\jdk-17.0.20.1+1')

OPENS = ['java.base/java.util', 'java.base/java.lang', 'java.base/java.lang.invoke',
         'java.base/java.util.concurrent', 'java.base/java.time',
         'java.base/java.util.concurrent.atomic', 'java.base/java.net',
         'java.base/java.io', 'java.base/java.nio']


def main():
    if len(sys.argv) < 2:
        print('用法: python rt/submit_sql.py <sql 文件>')
        return 1
    sql_file = os.path.abspath(sys.argv[1])

    lib = os.path.join(FLINK_HOME, 'lib')
    conf = os.path.join(FLINK_HOME, 'conf')
    opt = os.path.join(FLINK_HOME, 'opt')
    extra = [os.path.join(opt, n) for n in
             ('flink-sql-client-1.20.6.jar', 'flink-python-1.20.6.jar', 'flink-sql-gateway-1.20.6.jar')]
    extra = [p for p in extra if os.path.exists(p)]
    cp = ';'.join([os.path.join(lib, '*'), conf] + extra)

    java = os.path.join(JAVA, 'bin', 'java.exe')
    cmd = [java]
    cmd += ['--add-opens=%s=ALL-UNNAMED' % p for p in OPENS]
    cmd += ['-Dlog4j2.configurationFile=file:///' + os.path.join(conf, 'log4j2.properties').replace('\\', '/'),
            '-Djava.io.tmpdir=C:\\rt\\tmp',
            '-cp', cp,
            'org.apache.flink.table.client.SqlClient', '-f', sql_file]

    env = dict(os.environ)
    env['FLINK_CONF_DIR'] = conf
    env['FLINK_HOME'] = FLINK_HOME
    print('提交:', os.path.basename(sql_file))
    p = subprocess.run(cmd, env=env, capture_output=True, text=True, encoding='utf-8', errors='ignore')
    out = (p.stdout or '') + (p.stderr or '')
    for line in out.splitlines():
        if any(k in line for k in ('Job ID', 'Exception', 'ERROR', 'Caused by')):
            print('  ' + line)
    print('退出码:', p.returncode)
    return p.returncode


if __name__ == '__main__':
    sys.exit(main())
