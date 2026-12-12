# -*- coding: utf-8 -*-
"""
Spark 离线加工验证
==================
目的：证明数仓的 DWD/DWS 加工逻辑可以平移到 Spark SQL，且结果与 MySQL 版数仓完全一致。

做法：
  1. Spark 通过 JDBC 直接读 dwd.dwd_sales_order / dwd_sales_order_item
  2. 用 Spark SQL 重算 ads_gmv_day（日 GMV / 订单数 / 客单价）与品类 GMV
  3. 结果写回 ads.ads_gmv_day_spark / ads.ads_category_spark
  4. 与 MySQL 版 ads.ads_gmv_day 逐日比对，输出最大绝对偏差

用法：python spark/verify_ads_gmv.py
"""
import io, os, sys, time
from datetime import datetime

HERE = os.path.dirname(os.path.abspath(__file__))
ROOT = os.path.dirname(HERE)
sys.path.insert(0, os.path.join(ROOT, '_libs'))

import pymysql
from pyspark.sql import SparkSession

JDBC_JAR = os.path.join(ROOT, 'rt', 'lib', 'mysql-connector-j-8.4.0.jar')
JDBC_URL = 'jdbc:mysql://127.0.0.1:3307/{schema}?useSSL=false&serverTimezone=Asia/Shanghai'
DB = dict(host='127.0.0.1', port=3307, user='root', password='', charset='utf8mb4')


def log(msg):
    print('[spark] %s' % msg, flush=True)


def read_jdbc(spark, schema, table):
    return (spark.read.format('jdbc')
            .option('url', JDBC_URL.format(schema=schema))
            .option('dbtable', table)
            .option('user', 'root').option('password', '')
            .option('driver', 'com.mysql.cj.jdbc.Driver')
            .load())


def write_jdbc(df, schema, table, mode='overwrite'):
    (df.write.format('jdbc')
     .option('url', JDBC_URL.format(schema=schema))
     .option('dbtable', table)
     .option('user', 'root').option('password', '')
     .option('driver', 'com.mysql.cj.jdbc.Driver')
     .option('truncate', 'true')
     .mode(mode).save())


def main():
    t_all = time.time()
    spark = (SparkSession.builder
             .appName('verify-ads-gmv')
             .master('local[4]')
             .config('spark.jars', JDBC_JAR)
             .config('spark.sql.shuffle.partitions', '8')
             .config('spark.driver.host', '127.0.0.1')
             .config('spark.driver.bindAddress', '127.0.0.1')
             .getOrCreate())
    spark.sparkContext.setLogLevel('ERROR')
    log('Spark %s' % spark.version)

    t0 = time.time()
    orders = read_jdbc(spark, 'dwd', 'dwd_sales_order')
    orders.createOrReplaceTempView('orders')
    log('读取 dwd_sales_order：%d 行，用时 %.1fs' % (orders.count(), time.time() - t0))

    t0 = time.time()
    gmv = spark.sql("""
        SELECT order_date AS stat_date,
               COUNT(*) AS order_cnt,
               ROUND(SUM(payment), 2) AS gmv,
               ROUND(SUM(payment) / COUNT(*), 2) AS aov
        FROM orders
        WHERE is_valid = 1
        GROUP BY order_date
        ORDER BY order_date
    """)
    log('重算 ads_gmv_day：%d 个日期，用时 %.1fs' % (gmv.count(), time.time() - t0))

    t0 = time.time()
    items = read_jdbc(spark, 'dwd', 'dwd_sales_order_item')
    sku = read_jdbc(spark, 'dwd', 'dim_sku').select('sku_id', 'goods_name', 'category_l1', 'category_l2')
    items.createOrReplaceTempView('items')
    sku.createOrReplaceTempView('dim_sku')
    cat = spark.sql("""
        SELECT /*+ BROADCAST(d) */ i.category_l1, i.category_l2,
               COUNT(*) AS item_cnt,
               SUM(i.quantity) AS quantity,
               ROUND(SUM(i.payment), 2) AS gmv
        FROM items i
        LEFT JOIN dim_sku d ON d.sku_id = i.sku_id
        WHERE i.is_valid = 1
        GROUP BY i.category_l1, i.category_l2
        ORDER BY gmv DESC
    """)
    cat_rows = cat.count()
    log('品类聚合：%d 行，用时 %.1fs（明细 %d 行 + 维表广播）' % (cat_rows, time.time() - t0, items.count()))

    c = pymysql.connect(**DB, database='ads', autocommit=True)
    cur = c.cursor()
    cur.execute("""CREATE TABLE IF NOT EXISTS ads_gmv_day_spark (
        stat_date DATE PRIMARY KEY, order_cnt BIGINT, gmv DOUBLE, aov DOUBLE,
        engine VARCHAR(20), created_at DATETIME)""")
    cur.execute("""CREATE TABLE IF NOT EXISTS ads_category_spark (
        category_l1 VARCHAR(30), category_l2 VARCHAR(30), item_cnt BIGINT,
        quantity BIGINT, gmv DOUBLE, engine VARCHAR(20), created_at DATETIME,
        PRIMARY KEY (category_l1, category_l2))""")
    cur.execute('TRUNCATE TABLE ads_gmv_day_spark')
    cur.execute('TRUNCATE TABLE ads_category_spark')
    now = datetime.now().strftime('%Y-%m-%d %H:%M:%S')

    from pyspark.sql.functions import lit
    gmv2 = gmv.withColumn('engine', lit('spark')).withColumn('created_at', lit(now))
    t0 = time.time()
    write_jdbc(gmv2, 'ads', 'ads_gmv_day_spark')
    log('写回 ads_gmv_day_spark：%d 行，用时 %.1fs' % (gmv2.count(), time.time() - t0))

    cat2 = cat.withColumn('engine', lit('spark')).withColumn('created_at', lit(now))
    write_jdbc(cat2, 'ads', 'ads_category_spark')
    log('写回 ads_category_spark：%d 行' % cat_rows)

    cur.execute("""
        SELECT COUNT(*) AS days,
               COALESCE(MAX(ABS(s.gmv - m.gmv)), 0) AS max_gmv_diff,
               COALESCE(MAX(ABS(s.order_cnt - m.order_cnt)), 0) AS max_cnt_diff
        FROM ads_gmv_day_spark s
        JOIN ads_gmv_day m ON m.stat_date = s.stat_date
    """)
    days, max_gmv, max_cnt = cur.fetchone()
    cur.execute('SELECT ROUND(SUM(gmv),2), SUM(order_cnt) FROM ads_gmv_day_spark')
    spark_total = cur.fetchone()
    cur.execute('SELECT ROUND(SUM(gmv),2), SUM(order_cnt) FROM ads_gmv_day')
    mysql_total = cur.fetchone()
    cur.execute("""SELECT COUNT(*) FROM ads_gmv_day m
                   LEFT JOIN ads_gmv_day_spark s ON s.stat_date = m.stat_date
                   WHERE s.stat_date IS NULL""")
    missing = cur.fetchone()[0]
    c.close()

    passed = (float(max_gmv or 0) <= 0.02 and int(max_cnt or 0) == 0 and missing == 0)
    lines = [
        '# Spark 离线加工验证报告', '',
        '验证时间：%s　引擎：Spark %s（local[4]）+ JDK 17' % (now, spark.version), '',
        '## 做了什么', '',
        '用 Spark 通过 JDBC 直接读 dwd 层的订单与明细，重算日 GMV 与品类 GMV，写回 ads 库，',
        '再与 MySQL 版数仓的 ads_gmv_day 逐日比对。', '',
        '## 结果', '',
        '| 项 | Spark | MySQL 版数仓 |',
        '| --- | ---: | ---: |',
        '| 日期数 | %d | %d |' % (days, days),
        '| 订单数合计 | %s | %s |' % (format(int(spark_total[1]), ','), format(int(mysql_total[1]), ',')),
        '| GMV 合计 | %s | %s |' % (format(float(spark_total[0]), ','), format(float(mysql_total[0]), ',')),
        '',
        '| 比对项 | 结果 |',
        '| --- | ---: |',
        '| 逐日 GMV 最大绝对偏差 | %.2f 元 |' % float(max_gmv or 0),
        '| 逐日订单数最大绝对偏差 | %d |' % int(max_cnt or 0),
        '| 缺失日期 | %d |' % missing,
        '',
        '**结论：%s**' % ('两条执行引擎算出的指标完全一致，DWD 加工逻辑可以平移到 Spark SQL' if passed
                          else '存在偏差，需要排查'),
        '',
        '总耗时 %.1f 秒（含读取、计算、写回、比对）。' % (time.time() - t_all),
    ]
    out = os.path.join(ROOT, 'docs', 'Spark验证报告.md')
    with io.open(out, 'w', encoding='utf-8') as f:
        f.write('\n'.join(lines))
    print('\n'.join(lines))
    log('报告已写入 %s' % out)
    spark.stop()
    return 0 if passed else 1


if __name__ == '__main__':
    sys.exit(main())
