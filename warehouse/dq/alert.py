# -*- coding: utf-8 -*-
"""
数仓告警通道（零依赖，仅标准库）
================================
与 ERP「外部提醒通知系统」同一套 Webhook 协议（飞书 / 钉钉 / 企微），
由环境变量配置，不把任何密钥写进仓库：

  DQ_ALERT_WEBHOOK   必填，完整 Webhook 地址；未配置时只写日志，不报错（本地/CI 友好）
  DQ_ALERT_TYPE      可选：FEISHU（默认）/ DINGTALK / WECHAT
  DQ_ALERT_SECRET    可选：钉钉机器人加签密钥
  DQ_ALERT_TIMEOUT   可选：秒，默认 5

入口：
  notify(title, content) -> bool           发送一条告警；未配置渠道返回 True
  notify_dq_failure(result) -> bool        按 run_dq() 的结果拼装质量门禁失败告警
  notify_task_failure(command, error) -> bool  调度任务异常告警
自测：
  python dq/alert.py --selftest            起本地 HTTP 服务，验证三种渠道请求格式与钉钉签名
"""
import base64
import hashlib
import hmac
import json
import os
import sys
import time
import urllib.parse
import urllib.request

DEFAULT_TIMEOUT = 5


def log(msg):
    print('[alert] %s' % msg, flush=True)


def _env(name, default=''):
    return (os.environ.get(name) or default).strip()


def configured():
    return bool(_env('DQ_ALERT_WEBHOOK'))


def _post(url, payload, timeout):
    data = json.dumps(payload, ensure_ascii=False).encode('utf-8')
    req = urllib.request.Request(url, data=data, method='POST',
                                 headers={'Content-Type': 'application/json; charset=utf-8'})
    with urllib.request.urlopen(req, timeout=timeout) as resp:
        return resp.read().decode('utf-8', 'ignore')


def feishu_payload(title, content):
    return {'msg_type': 'text', 'content': {'text': title + '\n\n' + content}}


def wechat_payload(title, content):
    return {'msgtype': 'markdown', 'markdown': {'content': '## ' + title + '\n' + content}}


def dingtalk_payload(title, content):
    return {'msgtype': 'markdown', 'markdown': {'title': title, 'text': '## ' + title + '\n\n' + content}}


def dingtalk_signed_url(webhook, secret, timestamp):
    """与 Java DingTalkNotifier 相同的加签规则：HmacSHA256(timestamp + "\\n" + secret) -> Base64 -> URLEncode"""
    sign = ''
    if secret:
        mac = hmac.new(secret.encode('utf-8'), ('%d\n%s' % (timestamp, secret)).encode('utf-8'), hashlib.sha256)
        sign = urllib.parse.quote_plus(base64.b64encode(mac.digest()).decode('utf-8'))
    sep = '&' if '?' in webhook else '?'
    return webhook + sep + 'timestamp=%d&sign=%s' % (timestamp, sign)


def _send(webhook, channel_type, secret, title, content, timeout):
    ctype = (channel_type or 'FEISHU').upper()
    if ctype == 'FEISHU':
        body = _post(webhook, feishu_payload(title, content), timeout)
        ok = ('"code":0' in body) or ('"StatusCode":0' in body)
    elif ctype == 'DINGTALK':
        url = dingtalk_signed_url(webhook, secret, int(time.time() * 1000))
        body = _post(url, dingtalk_payload(title, content), timeout)
        ok = '"ok"' in body
    elif ctype == 'WECHAT':
        body = _post(webhook, wechat_payload(title, content), timeout)
        ok = '"errcode":0' in body
    else:
        log('未知渠道类型 %s，已跳过' % ctype)
        return False
    if not ok:
        log('%s 返回异常: %s' % (ctype, body[:200]))
    return ok


def notify(title, content):
    """发送告警。未配置 DQ_ALERT_WEBHOOK 时只写日志并返回 True；发送失败返回 False。"""
    webhook = _env('DQ_ALERT_WEBHOOK')
    if not webhook:
        log('未配置 DQ_ALERT_WEBHOOK，跳过外部推送：%s' % title)
        return True
    try:
        timeout = float(_env('DQ_ALERT_TIMEOUT', str(DEFAULT_TIMEOUT)))
    except ValueError:
        timeout = DEFAULT_TIMEOUT
    try:
        ok = _send(webhook, _env('DQ_ALERT_TYPE', 'FEISHU'), _env('DQ_ALERT_SECRET'), title, content, timeout)
    except Exception as ex:
        log('告警推送异常: %s' % ex)
        ok = False
    log('%s %s' % ('已推送' if ok else '推送失败', title))
    return ok


def dq_failure_message(result):
    failed_rules = result.get('failed_rules') or []
    lines = [
        '业务日期：%s' % result.get('date'),
        '质量分：%.2f   规则：%d 条，通过 %d，失败 %d' % (
            float(result.get('score') or 0), int(result.get('total') or 0),
            int(result.get('passed') or 0), int(result.get('failed') or 0)),
        '检查行数：%s，失败行数：%s' % (result.get('check_rows'), result.get('fail_rows')),
        '失败规则：%s' % ('；'.join(failed_rules[:10]) + (' 等' if len(failed_rules) > 10 else '') or '无'),
        '处理：python etl/run_batch.py dq --date %s 复跑；看板 /api/dq?date=%s 查看明细' % (
            result.get('date'), result.get('date')),
    ]
    return '数仓质量门禁失败 %s' % result.get('date'), '\n'.join(lines)


def notify_dq_failure(result):
    title, content = dq_failure_message(result)
    return notify(title, content)


def notify_task_failure(command, error):
    title = '数仓调度任务失败'
    content = '命令：python etl/run_batch.py %s\n错误：%s\n处理：已按重试策略重试仍失败，请查看 ods.etl_batch 中 FAILED 记录' % (
        command or '(unknown)', str(error)[:800])
    return notify(title, content)


def selftest():
    """本地起 HTTP 服务，验证三种渠道的请求路径、请求体与钉钉签名，不访问外网。"""
    from http.server import BaseHTTPRequestHandler, HTTPServer
    import threading

    captured = []

    class Handler(BaseHTTPRequestHandler):
        def do_POST(self):
            length = int(self.headers.get('Content-Length') or 0)
            body = self.rfile.read(length).decode('utf-8')
            captured.append((self.path, json.loads(body)))
            if self.path.startswith('/feishu'):
                resp = '{"code":0}'
            elif self.path.startswith('/ding'):
                resp = '{"ok":true}'
            else:
                resp = '{"errcode":0}'
            raw = resp.encode('utf-8')
            self.send_response(200)
            self.send_header('Content-Type', 'application/json')
            self.send_header('Content-Length', str(len(raw)))
            self.end_headers()
            self.wfile.write(raw)

        def log_message(self, fmt, *args):
            pass

    srv = HTTPServer(('127.0.0.1', 0), Handler)
    port = srv.server_address[1]
    threading.Thread(target=srv.serve_forever, daemon=True).start()
    try:
        base = 'http://127.0.0.1:%d' % port
        # 飞书
        assert _send(base + '/feishu', 'FEISHU', '', '标题F', '内容F', 3)
        path, body = captured[-1]
        assert body['msg_type'] == 'text' and body['content']['text'] == '标题F\n\n内容F', body
        # 企微
        assert _send(base + '/wechat', 'WECHAT', '', '标题W', '内容W', 3)
        _, body = captured[-1]
        assert body['msgtype'] == 'markdown' and body['markdown']['content'] == '## 标题W\n内容W', body
        # 钉钉（带加签）
        assert _send(base + '/ding', 'DINGTALK', 'SECtest', '标题D', '内容D', 3)
        path, body = captured[-1]
        assert body['msgtype'] == 'markdown' and body['markdown']['title'] == '标题D', body
        query = urllib.parse.parse_qs(urllib.parse.urlparse(path).query)
        ts = int(query['timestamp'][0])
        expect = base64.b64encode(hmac.new(b'SECtest', ('%d\nSECtest' % ts).encode('utf-8'), hashlib.sha256).digest()).decode('utf-8')
        assert query['sign'][0] == expect, (query['sign'][0], expect)
        # DQ 失败消息
        title, content = dq_failure_message(dict(date='2026-12-17', total=23, passed=20, failed=3, score=88.5,
                                                 check_rows=1000, fail_rows=8,
                                                 failed_rules=['ODS_003 金额恒等式', 'ODS_005 时间顺序']))
        assert '2026-12-17' in title and 'ODS_003' in content and '88.50' in content, (title, content)
        # 未配置渠道：不报错，返回 True
        old = os.environ.pop('DQ_ALERT_WEBHOOK', None)
        try:
            assert notify('t', 'c') is True
        finally:
            if old is not None:
                os.environ['DQ_ALERT_WEBHOOK'] = old
        print('SELFTEST PASS: FEISHU / WECHAT / DINGTALK(sign) payload + dq_failure_message')
        return 0
    finally:
        srv.shutdown()


if __name__ == '__main__':
    if '--selftest' in sys.argv:
        sys.exit(selftest())
    print(__doc__)