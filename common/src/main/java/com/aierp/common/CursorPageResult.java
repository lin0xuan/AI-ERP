package com.aierp.common;

import lombok.Data;

import java.io.Serializable;
import java.util.List;

/** 游标分页响应：不依赖 OFFSET，total 可通过 includeTotal=false 在后续翻页省略。 */
@Data
public class CursorPageResult<T> implements Serializable {
    private int code = 200;
    private String msg = "查询成功";
    private List<T> rows;
    /** 仅在 includeTotal=true 或第一页时返回；后续页为 null，前端沿用首页总数。 */
    private Long total;
    private int pageSize;
    private boolean hasMore;
    private String nextCursor;
}