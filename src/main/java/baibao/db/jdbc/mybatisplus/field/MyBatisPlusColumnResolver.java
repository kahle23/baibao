/*
 * Copyright (c) 2019. the original author or authors.
 * BaiBao is licensed under the "LICENSE" file in the project's root directory.
 */

package baibao.db.jdbc.mybatisplus.field;

import com.baomidou.mybatisplus.core.metadata.TableFieldInfo;
import com.baomidou.mybatisplus.core.metadata.TableInfo;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.github.yulichang.toolkit.TableList;
import com.github.yulichang.wrapper.MPJLambdaWrapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * MPJ wrapper 的"字段名 → 列名"白名单解析器，排序器与查询器共用.<br />
 * <p>解析规则：无联表时按主实体白名单（含主键，尊重 {@code @TableField} 的自定义列名）命中，
 * 输出裸列名；有联表时读取 wrapper 的联表注册表（{@link com.github.yulichang.toolkit.TableList}），
 * 属性唯一命中才输出 {@code 别名.列名}（如 {@code "t1.payer_name"}）；重名属性（多张表都有）
 * 与全部未命中都返回 null（绝不拼接外部传入的列名），由调用方跳过并告警，重名可经
 * {@link #OPTION_COLUMN_MAPPING} 或覆写调用方的 {@code resolveColumn} 消歧.
 * <p>已知限制：联表解析依赖 MPJ 的 TableList 公开 API，读取失败时回退主实体白名单；
 * 同一实体 join 两次（自联）时按首个别名解析.
 *
 * @author Kahle
 */
public final class MyBatisPlusColumnResolver {
    private static final Logger log = LoggerFactory.getLogger(MyBatisPlusColumnResolver.class);
    private static final Map<Class<?>, EntityColumns> COLUMNS_CACHE = new ConcurrentHashMap<>();

    /**
     * 通用选项中"自定义列映射"的约定 key：对应"字段名 → 列名/列表达式"的 Map（含 Dict）.
     * <p>排序器与查询器共用同一约定（谁调用谁定制）：虚拟/计算键（CASE WHEN、算式、
     * 子查询等非实体属性）与跨表重名消歧都走这里，命中即用，不走自动白名单.
     */
    public static final String OPTION_COLUMN_MAPPING = "columnMapping";

    private MyBatisPlusColumnResolver() {
    }

    /**
     * 从通用选项中取约定的自定义列映射：{@link #OPTION_COLUMN_MAPPING} 对应的 Map（含 Dict）.
     *
     * @param options 通用扩展选项（可为 null）
     * @return 自定义列映射，无则 null
     */
    public static Map<?, ?> getOptionColumnMapping(Map<String, Object> options) {
        if (options == null) { return null; }
        Object mapping = options.get(OPTION_COLUMN_MAPPING);
        return mapping instanceof Map ? (Map<?, ?>) mapping : null;
    }

    /**
     * 字段名到列名/列表达式的解析（防注入核心），默认实现即"联表自动白名单".
     *
     * @param wrapper 查询目标（可读取联表注册表 {@link com.github.yulichang.toolkit.TableList}）
     * @param entityClass 主实体类型
     * @param field 字段名（已去空白）
     * @return 命中返回列名/列表达式，不认识返回 null（调用方跳过该项）
     */
    public static String resolveColumn(MPJLambdaWrapper<?> wrapper, Class<?> entityClass, String field) {
        Map<String, EntityColumns> tables = getTableColumns(wrapper, entityClass);
        // 无联表（或联表信息不可用）：主实体白名单，裸列名（与既有行为一致）
        if (tables == null) {
            return getEntityColumns(entityClass).propertyToColumn.get(field);
        }
        // 联表场景：全表联合白名单，唯一命中才带别名前缀输出；多表重名视为歧义
        String column = null;
        int hits = 0;
        for (Map.Entry<String, EntityColumns> table : tables.entrySet()) {
            String col = table.getValue().propertyToColumn.get(field);
            if (col != null) {
                hits++;
                column = table.getKey() + "." + col;
            }
        }
        if (hits > 1) {
            log.warn("MyBatisPlusColumnResolver: '{}' matches columns of {} joined tables, ambiguous", field, hits);
            return null;
        }
        return column;
    }

    /**
     * 取联表候选（别名前缀 → 列白名单，主表在前，按实体类去重）.
     * <p>无联表、{@link com.github.yulichang.toolkit.TableList} 缺失或解析异常时返回 null，
     * 回退主实体白名单；读取 TableList 的过程整体防御，联表解析失败不影响查询本身.
     *
     * @param wrapper 查询目标
     * @param entityClass 主实体类型（TableList 缺主表信息时兜底）
     * @return 别名前缀 → 列白名单（至少两张表），或 null（回退主实体白名单）
     */
    public static Map<String, EntityColumns> getTableColumns(MPJLambdaWrapper<?> wrapper, Class<?> entityClass) {
        try {
            TableList tableList = wrapper.getTableList();
            if (tableList == null) { return null; }
            List<TableList.Node> nodes = tableList.getAll();
            if (nodes == null || nodes.isEmpty()) { return null; }
            Class<?> rootClass = tableList.getRootClass() != null ? tableList.getRootClass() : entityClass;
            Map<String, EntityColumns> tables = new LinkedHashMap<>();
            putTableColumns(tables, tableList, rootClass);
            Set<Class<?>> seen = new HashSet<>();
            seen.add(rootClass);
            for (TableList.Node node : nodes) {
                if (node == null || node.getClazz() == null || !seen.add(node.getClazz())) { continue; }
                putTableColumns(tables, tableList, node.getClazz());
            }
            // 只有主表说明没有真正的联表，按无联表处理（裸列名，兼容既有行为）
            return tables.size() > 1 ? tables : null;
        }
        catch (Throwable e) {
            log.debug("MyBatisPlusColumnResolver: resolve join tables failed, fallback to main entity whitelist", e);
            return null;
        }
    }

    private static void putTableColumns(Map<String, EntityColumns> tables, TableList tableList, Class<?> clazz) {
        try {
            String prefix = tableList.getPrefixByClass(clazz);
            if (prefix != null) {
                tables.put(prefix, getEntityColumns(clazz));
            }
        }
        catch (Throwable e) {
            log.debug("MyBatisPlusColumnResolver: resolve table prefix failed for [{}]", clazz, e);
        }
    }

    /**
     * 取实体列白名单（属性→列名，含主键），按实体类缓存.
     *
     * @param entityClass 主实体类型
     * @return 实体列白名单
     */
    public static EntityColumns getEntityColumns(Class<?> entityClass) {
        EntityColumns columns = COLUMNS_CACHE.get(entityClass);
        if (columns != null) { return columns; }
        // 解析 MyBatis-Plus 实体元数据
        TableInfo info = TableInfoHelper.getTableInfo(entityClass);
        if (info == null) {
            throw new IllegalStateException("Not a MyBatis-Plus entity: " + entityClass);
        }
        columns = new EntityColumns();
        // 主键（允许按 id 排序/查询）
        if (info.getKeyProperty() != null && info.getKeyColumn() != null) {
            columns.propertyToColumn.put(info.getKeyProperty(), info.getKeyColumn());
        }
        // 普通字段（自动尊重 @TableField 的自定义列名）
        for (TableFieldInfo f : info.getFieldList()) {
            columns.propertyToColumn.put(f.getProperty(), f.getColumn());
        }
        // 合入缓存（并发时保留先入者）
        EntityColumns prev = COLUMNS_CACHE.putIfAbsent(entityClass, columns);
        return prev != null ? prev : columns;
    }

    /**
     * 实体列白名单.
     */
    public static class EntityColumns {
        final Map<String, String> propertyToColumn = new HashMap<>();
    }

}
