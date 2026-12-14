package com.aierp.model.request;

import lombok.Data;
import lombok.EqualsAndHashCode;

/** @deprecated 采购明细统一使用 {@link com.aierp.model.bo.PurchaseOrderAddItemBo}。 */
@Deprecated
@Data
@EqualsAndHashCode(callSuper = true)
public class PurchaseOrderAddItemBo extends com.aierp.model.bo.PurchaseOrderAddItemBo {
}
