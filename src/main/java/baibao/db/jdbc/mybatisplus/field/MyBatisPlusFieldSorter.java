/*
 * Copyright (c) 2019. the original author or authors.
 * BaiBao is licensed under the "LICENSE" file in the project's root directory.
 */

package baibao.db.jdbc.mybatisplus.field;

import kunlun.data.search.Sorter;
import kunlun.data.search.model.SortDirection;
import kunlun.data.search.model.SortField;
import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.github.yulichang.wrapper.MPJLambdaWrapper;
import kunlun.util.Assert;
import kunlun.util.CastUtil;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.List;
import java.util.Map;

/**
 * 排序器的 MyBatis-Plus 实现，经 SPI 注册.<br />
 * <p>支持的排序目标：MyBatis-Plus-Join 的 {@link com.github.yulichang.wrapper.MPJLambdaWrapper}
 * 与 MP 原生的 {@link com.baomidou.mybatisplus.core.conditions.query.QueryWrapper}；
 * MP 的 {@code LambdaQueryWrapper} 列参数绑定 {@code SFunction}，字符串列无法排序，不在支持范围.
 * <p>列解析：先查通用选项中的自定义列映射
 * （{@link MyBatisPlusColumnResolver#OPTION_COLUMN_MAPPING}），
 * 未命中再走共享解析器 {@link MyBatisPlusColumnResolver} 的实体白名单.
 *
 * @author Kahle
 */
public class MyBatisPlusFieldSorter implements Sorter {
    private static final Logger log = LoggerFactory.getLogger(MyBatisPlusFieldSorter.class);

    @Override
    public boolean supports(Object target) {

        return target instanceof MPJLambdaWrapper || target instanceof QueryWrapper;
    }

    @Override
    public boolean applySort(Object target, Class<?> entityClass, List<SortField> sortFields, Map<String, Object> options) {
        if (target == null || entityClass == null) { return false; }
        Assert.isTrue(supports(target),
                "This object [" + target + "] is not supported by [" + getClass().getName() + "]. ");
        if (sortFields == null || sortFields.isEmpty()) { return false; }
        // MPJ 的 wrapper 才有联表注册表（可走联表自动白名单），MP 的 QueryWrapper 仅走主实体白名单
        MPJLambdaWrapper<?> mpjWrapper = target instanceof MPJLambdaWrapper ? CastUtil.cast(target) : null;
        Map<?, ?> optionMapping = getOptionColumnMapping(options);
        int applied = 0;
        // 按调用方传入顺序逐项追加，顺序即排序优先级；单项解析失败只跳过，不中断其余项
        for (SortField item : sortFields) {
            if (item == null || item.getField() == null || item.getField().trim().isEmpty()) { continue; }
            String field = item.getField().trim();
            // 命名选项映射优先（谁调用谁定制），未命中再走自动白名单
            String column = null;
            if (optionMapping != null) {
                Object custom = optionMapping.get(field);
                if (custom != null) { column = String.valueOf(custom); }
            }
            if (column == null) {
                column = mpjWrapper != null
                        ? resolveColumn(mpjWrapper, entityClass, field)
                        : MyBatisPlusColumnResolver.getEntityColumns(entityClass).propertyToColumn.get(field);
            }
            if (column == null) {
                log.warn("MyBatisPlusFieldSorter: '{}' is not a sortable column of {}, skipped", field, entityClass.getName());
                continue;
            }
            boolean isAsc = SortDirection.of(item.getOrder()).isAsc();
            if (mpjWrapper != null) {
                mpjWrapper.orderBy(true, isAsc, column);
            }
            else {
                ((QueryWrapper<?>) target).orderBy(true, isAsc, column);
            }
            applied++;
        }
        return applied > 0;
    }

    /**
     * 从通用选项中取约定的自定义列映射：{@link MyBatisPlusColumnResolver#OPTION_COLUMN_MAPPING}
     * 对应的 Map（含 Dict）.
     *
     * @param options 通用扩展选项（可为 null）
     * @return 自定义列映射，无则 null
     */
    protected Map<?, ?> getOptionColumnMapping(Map<String, Object> options) {

        return MyBatisPlusColumnResolver.getOptionColumnMapping(options);
    }

    /**
     * 字段名到列名/列表达式的解析（防注入核心），默认实现委托共享解析器
     * {@link MyBatisPlusColumnResolver}（即"联表自动白名单"，规则见其类注释）.
     * <p>大多数定制（虚拟/计算排序键、跨表重名消歧）经通用选项传入命名映射即可，无需覆写本方法；
     * 仅当需要读取 wrapper/query 动态决策时才覆写，
     * 未识别的字段记得交回 {@code super.resolveColumn(...)} 走默认解析.
     *
     * @param wrapper 排序目标（可读取联表注册表）
     * @param entityClass 主实体类型
     * @param field 字段名（已去空白）
     * @return 命中返回列名/列表达式，不认识返回 null（跳过该项）
     */
    protected String resolveColumn(MPJLambdaWrapper<?> wrapper, Class<?> entityClass, String field) {

        return MyBatisPlusColumnResolver.resolveColumn(wrapper, entityClass, field);
    }

}
