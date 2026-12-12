# -*- coding: utf-8 -*-
import io, re
p = 'C:/Users/00xuan/Desktop/AI_ERP/qihang-erp-open/warehouse/etl/gen_source_data.py'
src = io.open(p, encoding='utf-8').read()
new = io.open('C:/Users/00xuan/Desktop/AI_ERP/qihang-erp-open/warehouse/etl/_gen_supply_new.py', encoding='utf-8').read()
start = src.index('def gen_supply(')
end = src.index('PO_COLS = [', start)
src = src[:start] + new + '\n\n' + src[end:]
io.open(p, 'w', encoding='utf-8').write(src)
print('spliced ok')
