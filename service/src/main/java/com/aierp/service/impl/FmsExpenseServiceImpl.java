package com.aierp.service.impl;

import com.aierp.common.PageQuery;
import com.aierp.common.PageResult;
import com.aierp.mapper.FmsExpenseItemMapper;
import com.aierp.model.dto.ImportResult;
import com.aierp.model.entity.FmsExpense;
import com.aierp.model.entity.FmsExpenseItem;
import com.aierp.model.query.ExpenseApplicationQuery;
import com.aierp.mapper.FmsExpenseMapper;
import com.aierp.service.FmsExpenseService;
import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.UpdateWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.baomidou.mybatisplus.extension.service.impl.ServiceImpl;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;
import java.util.UUID;

/**
 * 费用管理服务实现类
 * @author qihang
 * @date 2026-04-20
 */
@Slf4j
@Service
public class FmsExpenseServiceImpl extends ServiceImpl<FmsExpenseMapper, FmsExpense> implements FmsExpenseService {

    @Autowired
    private FmsExpenseItemMapper expenseItemMapper;

    @Override
    public PageResult<FmsExpense> queryPageList(ExpenseApplicationQuery query, PageQuery pageQuery) {
        Page<FmsExpense> page = pageQuery.build();
        QueryWrapper<FmsExpense> wrapper = new QueryWrapper<>();
        if (query != null) {
            if (query.getMerchantId() != null) {
                wrapper.eq("merchant_id", query.getMerchantId());
            }
            if (query.getShopId() != null) {
                wrapper.eq("shop_id", query.getShopId());
            }
            if (query.getExpenseNo() != null) {
                wrapper.like("expense_no", query.getExpenseNo());
            }
            if (query.getExpenseType() != null) {
                wrapper.eq("expense_type", query.getExpenseType());
            }
            if (query.getStatus() != null) {
                wrapper.eq("status", query.getStatus());
            }
            if (query.getApplicant() != null) {
                wrapper.like("applicant", query.getApplicant());
            }
            if (query.getExpenseDateStart() != null) {
                wrapper.ge("expense_date", query.getExpenseDateStart());
            }
            if (query.getExpenseDateEnd() != null) {
                wrapper.le("expense_date", query.getExpenseDateEnd());
            }
        }
        wrapper.orderByDesc("create_time");
        page = baseMapper.selectPage(page, wrapper);
        return PageResult.build(page);
    }

    @Override
    @Transactional
    public boolean addExpense(FmsExpense expense, List<FmsExpenseItem> items) {
        // 生成申请单号
        expense.setExpenseNo("EXP" + System.currentTimeMillis() + UUID.randomUUID().toString().substring(0, 8));
        expense.setCreateTime(LocalDateTime.now());
        expense.setSettlementStatus(0);
        expense.setOrderCount(items != null ? items.size() : 0);

        // 进销存费用默认已审核，支出报销默认待审批
        if (expense.getExpenseType() != null && expense.getExpenseType() >= 10) {
            expense.setStatus(3); // 已审批
        } else {
            expense.setStatus(2); // 待审批
        }

        boolean result = save(expense);

        if (result && items != null && !items.isEmpty()) {
            for (FmsExpenseItem item : items) {
                item.setExpenseId(expense.getId());
                item.setSettlementStatus(0);
                item.setCreateTime(LocalDateTime.now());
                expenseItemMapper.insert(item);
            }
        }

        return result;
    }

    @Override
    @Transactional
    public boolean updateExpense(FmsExpense expense, List<FmsExpenseItem> items) {
        if (expense == null || expense.getId() == null) {
            return false;
        }
        expense.setUpdateTime(LocalDateTime.now());
        if (items != null) {
            expense.setOrderCount(items.size());
        }
        boolean result = updateById(expense);

        if (result && items != null) {
            // 删除旧的明细
            QueryWrapper<FmsExpenseItem> deleteWrapper = new QueryWrapper<>();
            deleteWrapper.eq("expense_id", expense.getId());
            expenseItemMapper.delete(deleteWrapper);

            // 插入新的明细
            for (FmsExpenseItem item : items) {
                item.setExpenseId(expense.getId());
                item.setSettlementStatus(0);
                item.setCreateTime(LocalDateTime.now());
                expenseItemMapper.insert(item);
            }
        }

        return result;
    }

    @Override
    @Transactional
    public boolean deleteExpense(Long id) {
        QueryWrapper<FmsExpenseItem> deleteWrapper = new QueryWrapper<>();
        deleteWrapper.eq("expense_id", id);
        expenseItemMapper.delete(deleteWrapper);
        return removeById(id);
    }

    @Override
    public boolean approveExpense(Long id, String approver) {
        if (id == null || approver == null || approver.isBlank()) {
            return false;
        }
        LocalDateTime now = LocalDateTime.now();
        UpdateWrapper<FmsExpense> uw = new UpdateWrapper<>();
        uw.eq("id", id)
          .eq("status", 2)
          .set("status", 3) // 已审批
          .set("approver", approver.trim())
          .set("approval_time", now)
          .set("update_time", now);
        return baseMapper.update(null, uw) == 1;
    }

    @Override
    public boolean payExpense(Long id, String payer) {
        if (id == null || payer == null || payer.isBlank()) {
            return false;
        }
        LocalDateTime now = LocalDateTime.now();
        UpdateWrapper<FmsExpense> uw = new UpdateWrapper<>();
        uw.eq("id", id)
          .eq("status", 3)
          .set("status", 5) // 已支付
          .set("payer", payer.trim())
          .set("paid_time", now)
          .set("update_time", now);
        return baseMapper.update(null, uw) == 1;
    }

    @Override
    public boolean closeExpense(Long id) {
        if (id == null) {
            return false;
        }
        UpdateWrapper<FmsExpense> uw = new UpdateWrapper<>();
        uw.eq("id", id)
          .in("status", 1, 2)
          .set("status", 4) // 已关闭/已驳回
          .set("update_time", LocalDateTime.now());
        return baseMapper.update(null, uw) == 1;
    }

    @Override
    public List<FmsExpenseItem> queryExpenseItems(Long expenseId) {
        QueryWrapper<FmsExpenseItem> queryWrapper = new QueryWrapper<>();
        queryWrapper.eq("expense_id", expenseId);
        queryWrapper.orderByDesc("create_time");
        return expenseItemMapper.selectList(queryWrapper);
    }

    @Override
    @Transactional
    public ImportResult batchImportExpenses(List<FmsExpense> expenses, String operator) {
        int successCount = 0;
        int duplicateCount = 0;
        int failCount = 0;
        
        for (FmsExpense expense : expenses) {
            try {
                boolean isDuplicate = false;
                
                if (expense.getItems() != null && !expense.getItems().isEmpty()) {
                    for (FmsExpenseItem item : expense.getItems()) {
                        if (isDuplicateExpense(expense.getExpenseType(), item.getOrderNo(), expense.getAmount())) {
                            isDuplicate = true;
                            break;
                        }
                    }
                }
                
                if (isDuplicate) {
                    duplicateCount++;
                    log.info("跳过重复费用: expenseType={}, orderNo={}, amount={}", 
                        expense.getExpenseType(), 
                        expense.getItems() != null && !expense.getItems().isEmpty() ? expense.getItems().get(0).getOrderNo() : "N/A",
                        expense.getAmount());
                    continue;
                }
                
                expense.setExpenseNo("EXP" + System.currentTimeMillis() + String.format("%04d", successCount));
                expense.setCreateTime(LocalDateTime.now());
                expense.setCreateBy(operator);
                expense.setSettlementStatus(0);
                expense.setOrderCount(expense.getItems() != null ? expense.getItems().size() : 0);
                expense.setStatus(3);

                if (save(expense)) {
                    if (expense.getItems() != null && !expense.getItems().isEmpty()) {
                        for (FmsExpenseItem item : expense.getItems()) {
                            item.setExpenseId(expense.getId());
                            item.setSettlementStatus(0);
                            item.setCreateTime(LocalDateTime.now());
                            expenseItemMapper.insert(item);
                        }
                    }
                    successCount++;
                } else {
                    failCount++;
                }
            } catch (Exception e) {
                failCount++;
                log.error("批量导入费用失败, expenseType={}", expense.getExpenseType(), e);
            }
        }
        
        log.info("批量导入完成: 成功={}, 重复跳过={}, 失败={}", successCount, duplicateCount, failCount);
        
        if (failCount > 0) {
            return ImportResult.fail(successCount, duplicateCount, failCount);
        }
        return ImportResult.success(successCount, duplicateCount);
    }
    
    private boolean isDuplicateExpense(Integer expenseType, String orderNo, BigDecimal amount) {
        if (orderNo == null || orderNo.isEmpty()) {
            return false;
        }
        
        QueryWrapper<FmsExpenseItem> itemQuery = new QueryWrapper<>();
        itemQuery.eq("order_no", orderNo);
        
        List<FmsExpenseItem> items = expenseItemMapper.selectList(itemQuery);
        
        for (FmsExpenseItem item : items) {
            FmsExpense expense = getById(item.getExpenseId());
            if (expense != null && 
                expense.getExpenseType().equals(expenseType) && 
                expense.getAmount().compareTo(amount) == 0) {
                return true;
            }
        }
        
        return false;
    }
}
