package com.aierp.common;

import com.baomidou.mybatisplus.core.metadata.OrderItem;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import lombok.Data;
import org.springframework.util.CollectionUtils;
import org.springframework.util.StringUtils;

import java.io.Serializable;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;

@Data
public class PageQuery implements Serializable {
    private Integer pageSize;
    private Integer pageNum;
    private String orderByColumn;
    private String isAsc;

    public static final int DEFAULT_PAGE_INDEX =1;
    public static final int DEFAULT_PAGE_SIZE = 10;

    public <T> Page<T> build() {
        Integer pageIndex = (getPageNum() == null || getPageNum() < 1) ? DEFAULT_PAGE_INDEX : getPageNum();
        Integer pageSize = (getPageSize() == null || getPageSize() < 1) ? DEFAULT_PAGE_SIZE : getPageSize();
        if (pageSize > 200) {
            pageSize = 200;
        }
        Page<T> page = new Page<>(pageIndex,pageSize);
        // 加上排序
        List<OrderItem> orderItems = buildOrderItem();
        if(!CollectionUtils.isEmpty(orderItems)){
            page.addOrder(orderItems);
        }
        return page;
    }

    private static final Pattern SAFE_ORDER_COLUMN =
            Pattern.compile("^[A-Za-z_][A-Za-z0-9_]*(?:\\.[A-Za-z_][A-Za-z0-9_]*)?$");

    private List<OrderItem> buildOrderItem(){
        List<OrderItem> list = new ArrayList<>();
        if(StringUtils.isEmpty(orderByColumn) || StringUtils.isEmpty(isAsc)){
            list.add(OrderItem.desc("id"));
            return list;
        }
        // split(..., -1) 保留尾部空段，避免 "asc," 被吞成单方向而静默复用到其他列
        String[] orderByArr = orderByColumn.split(",", -1);
        String[] isAscArr = isAsc.split(",", -1);
        if (isAscArr.length != 1 && isAscArr.length != orderByArr.length) {
            throw new ServiceException("排序参数格式不匹配：排序字段数与排序方向数不一致");
        }

        // 字段加上排序
        for (int i = 0; i < orderByArr.length; i++) {
            String orderByStr = orderByArr[i] == null ? "" : orderByArr[i].trim();
            if (!SAFE_ORDER_COLUMN.matcher(orderByStr).matches()) {
                throw new ServiceException("非法的排序字段：" + orderByStr);
            }
            String column = toSnakeCasePath(orderByStr);
            String rawDir = isAscArr.length == 1 ? isAscArr[0] : isAscArr[i];
            String isAscStr = rawDir == null ? "" : rawDir.trim().toLowerCase(Locale.ROOT);
            if("asc".equals(isAscStr)){
                list.add(OrderItem.asc(column));
            }else if("desc".equals(isAscStr)){
                list.add(OrderItem.desc(column));
            }else {
                throw new ServiceException("排序参数错误：排序方向仅支持 asc 或 desc");
            }
        }
        return list;
    }

    /** OrderItem 直接拼 SQL 列名，前端驼峰（createTime）在此转下划线（create_time），支持表别名前缀（o.createTime）。 */
    private static String toSnakeCasePath(String column) {
        String[] segments = column.split("\\.");
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < segments.length; i++) {
            if (i > 0) {
                sb.append('.');
            }
            String seg = segments[i]
                    .replaceAll("([A-Z]+)([A-Z][a-z])", "$1_$2")
                    .replaceAll("([a-z0-9])([A-Z])", "$1_$2")
                    .toLowerCase(Locale.ROOT);
            sb.append(seg);
        }
        return sb.toString();
    }

}
