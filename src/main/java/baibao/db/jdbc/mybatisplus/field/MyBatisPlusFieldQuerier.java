/*
 * Copyright (c) 2019. the original author or authors.
 * BaiBao is licensed under the "LICENSE" file in the project's root directory.
 */

package baibao.db.jdbc.mybatisplus.field;

import cn.hutool.core.util.ReflectUtil;
import com.github.yulichang.wrapper.MPJLambdaWrapper;
import kunlun.data.search.Querier;
import kunlun.data.search.model.MatchType;
import kunlun.data.search.model.QueryCondition;
import kunlun.util.Assert;
import kunlun.util.CastUtil;
import kunlun.util.StrUtil;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.lang.reflect.Field;
import java.util.List;
import java.util.Map;

import static kunlun.util.StrUtil.isBlank;

import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

import static kunlun.util.CollUtil.isNotEmpty;

/**
 * 查询器的 MyBatis-Plus 实现，经 SPI 注册；只支持 MyBatis-Plus-Join 的
 * {@link com.github.yulichang.wrapper.MPJLambdaWrapper}.<br />
 * <p>列解析与排序器共用 {@link MyBatisPlusColumnResolver}：先查通用选项中的自定义列映射，
 * 未命中再走实体白名单；列名只出自这两处，值经 wrapper 参数绑定.
 * <p>本实现的边界：条件只做 AND 连接，暂不支持 OR / 嵌套分组；裸日粒度值按「含当日全天」改写，
 * 判定口径见 {@link #isBareDate(Object)}.
 *
 * @author Kahle
 */
public class MyBatisPlusFieldQuerier implements Querier {
    private static final Logger log = LoggerFactory.getLogger(MyBatisPlusFieldQuerier.class);

    /**
     * 裸日期形状：严格 yyyy-MM-dd（位数固定），真实性与取值范围交由 LocalDate.parse 校验.
     */
    private static final Pattern BARE_DATE_PATTERN = Pattern.compile("\\d{4}-\\d{2}-\\d{2}");

    @Override
    public boolean supports(Object target) {

        return target instanceof MPJLambdaWrapper;
    }

    @Override
    public boolean applyConditions(Object target, Class<?> entityClass,
                                   List<QueryCondition> conditions, Map<String, Object> options) {
        if (target == null || entityClass == null) { return false; }
        Assert.isTrue(supports(target),
                "This object [" + target + "] is not supported by [" + getClass().getName() + "]. ");
        MPJLambdaWrapper<?> wrapper = CastUtil.cast(target);
        if (conditions == null || conditions.isEmpty()) { return false; }
        Map<?, ?> optionMapping = MyBatisPlusColumnResolver.getOptionColumnMapping(options);
        int applied = 0;
        // 按调用方传入顺序逐项追加；单项解析失败只跳过，不中断其余项
        for (QueryCondition item : conditions) {
            if (item == null) { continue; }
            String field = item.getField() == null ? null : item.getField().trim();
            if (StrUtil.isBlank(field)) { continue; }
            MatchType matchType = MatchType.of(item.getMatchType());
            if (matchType == null) {
                log.warn("MyBatisPlusFieldQuerier: matchType '{}' of '{}' is not supported, skipped",
                        item.getMatchType(), field);
                continue;
            }
            // 命名选项映射优先（谁调用谁定制），未命中再走自动白名单
            String column = null;
            if (optionMapping != null) {
                Object custom = optionMapping.get(field);
                if (custom != null) { column = String.valueOf(custom); }
            }
            if (column == null) {
                column = resolveColumn(wrapper, entityClass, field);
            }
            if (column == null) {
                log.warn("MyBatisPlusFieldQuerier: '{}' is not a condition column of {}, skipped",
                        field, entityClass.getName());
                continue;
            }
            // NOT_EMPTY 需要知道列在主实体上是否为 String 属性（决定是否追加 <> ''；
            // 选项映射/联表列在主实体上取不到对应属性时视为非字符串，只判 NULL）
            Field property = ReflectUtil.getField(entityClass, field);
            boolean stringProperty = property != null && property.getType() == String.class;
            if (applyMatch(wrapper, column, matchType, item, stringProperty)) { applied++; }
        }
        return applied > 0;
    }

    /**
     * 按匹配类型把单项条件追加到 wrapper（值槽位判空由本方法负责，空值跳过返回 false）.<br />
     *
     * @param wrapper 查询条件（追加目标）
     * @param column 已解析的列名/列表达式
     * @param matchType 匹配类型（非空）
     * @param condition 条件项（取值槽位）
     * @param stringProperty 列在主实体上是否为 String 属性（仅 {@code NOT_EMPTY} 消费：
     *                       为 true 时在 IS NOT NULL 基础上再追加 {@code <> ''}；非字符串属性、
     *                       或列来自选项映射/联表而在主实体上取不到对应属性时传 false，只判 NULL）
     * @return 条件实际生效返回 true，值缺失被跳过返回 false
     */
    protected boolean applyMatch(MPJLambdaWrapper<?> wrapper, String column, MatchType matchType,
                                 QueryCondition condition, boolean stringProperty) {
        Assert.notNull(matchType);
        Object value = valueOrNull(condition.getValue());
        switch (matchType) {
            case EQ:
                if (value == null) { break; }
                // 裸日期 → 当日区间（含当日全天）；显式带时间等其余值按字面等值
                if (isBareDate(value)) {
                    wrapper.ge(column, value);
                    wrapper.lt(column, nextDayString(value));
                    return true;
                }
                wrapper.eq(column, value);
                return true;
            case NE:
                if (value == null) { break; }
                wrapper.ne(column, value);
                return true;
            case GT:
                if (value == null) { break; }
                // 裸日期 → 从次日起（不含当日），避免字面 > 把当日本身算进"大于"
                if (isBareDate(value)) {
                    wrapper.ge(column, nextDayString(value));
                    return true;
                }
                wrapper.gt(column, value);
                return true;
            case GE:
                if (value == null) { break; }
                wrapper.ge(column, value);
                return true;
            case LT:
                if (value == null) { break; }
                wrapper.lt(column, value);
                return true;
            case LE:
                if (value == null) { break; }
                // 裸日期 → 含当日全天（上界取次日），避免字面 <= 只命中当日 0 点
                if (isBareDate(value)) {
                    wrapper.lt(column, nextDayString(value));
                    return true;
                }
                wrapper.le(column, value);
                return true;
            case LIKE:
                if (value == null) { break; }
                wrapper.like(column, value);
                return true;
            case NOT_LIKE:
                if (value == null) { break; }
                wrapper.notLike(column, value);
                return true;
            // 语义命名与 MP 方法名的对应：前缀匹配（值%）是 likeRight，后缀匹配（%值）是 likeLeft
            case LIKE_START:
                if (value == null) { break; }
                wrapper.likeRight(column, value);
                return true;
            case LIKE_END:
                if (value == null) { break; }
                wrapper.likeLeft(column, value);
                return true;
            case IN:
                if (!isNotEmpty(condition.getValues())) { break; }
                wrapper.in(column, condition.getValues());
                return true;
            case NOT_IN:
                if (!isNotEmpty(condition.getValues())) { break; }
                wrapper.notIn(column, condition.getValues());
                return true;
            case BETWEEN: {
                Object start = valueOrNull(condition.getStart());
                Object end = valueOrNull(condition.getEnd());
                // 两端皆空：条件缺失，跳过；仅一端：退化为单边比较（>= / <=）
                if (start != null && end != null) {
                    // 上界裸日期 → 半开区间（>= 起 AND < 次日），datetime 列含上界当天全天
                    if (isBareDate(end)) {
                        wrapper.ge(column, start);
                        wrapper.lt(column, nextDayString(end));
                        return true;
                    }
                    wrapper.between(column, start, end);
                    return true;
                }
                if (start != null) {
                    wrapper.ge(column, start);
                    return true;
                }
                if (end != null) {
                    // 仅上界且为裸日期 → 列 < 次日（含当日全天）
                    if (isBareDate(end)) {
                        wrapper.lt(column, nextDayString(end));
                        return true;
                    }
                    wrapper.le(column, end);
                    return true;
                }
                log.warn("MyBatisPlusFieldQuerier: BETWEEN '{}' has neither start nor end, skipped", condition.getField());
                break;
            }
            // 无值型：忽略值槽位
            case IS_NULL:
                wrapper.isNull(column);
                return true;
            case NOT_NULL:
                wrapper.isNotNull(column);
                return true;
            case NOT_EMPTY:
                // 非空：IS NOT NULL；字符串列再 <> ''（非字符串列没有"空串"概念，
                // 取不到属性类型时同样只判 NULL）
                wrapper.isNotNull(column);
                if (stringProperty) { wrapper.ne(column, ""); }
                return true;
            default:
                log.warn("MyBatisPlusFieldQuerier: matchType '{}' is not implemented, skipped", matchType);
        }
        return false;
    }

    /**
     * 字段名到列名/列表达式的解析（防注入核心），默认实现委托共享解析器
     * {@link MyBatisPlusColumnResolver}（即"联表自动白名单"，规则见其类注释）.
     * <p>大多数定制（虚拟/计算列、跨表重名消歧）经通用选项传入命名映射即可，无需覆写本方法；
     * 仅当需要读取 wrapper/query 动态决策时才覆写，
     * 未识别的字段记得交回 {@code super.resolveColumn(...)} 走默认解析.
     *
     * @param wrapper 查询目标（可读取联表注册表）
     * @param entityClass 主实体类型
     * @param field 字段名（已去空白）
     * @return 命中返回列名/列表达式，不认识返回 null（跳过该项）
     */
    protected String resolveColumn(MPJLambdaWrapper<?> wrapper, Class<?> entityClass, String field) {

        return MyBatisPlusColumnResolver.resolveColumn(wrapper, entityClass, field);
    }

    /**
     * 值的判空口径：null 或空白字符串视为未传（IfExists 语义）.
     *
     * @param value 待判断的值
     * @return 有值返回原值，未传返回 null
     */
    protected Object valueOrNull(Object value) {
        if (value == null) { return null; }
        return value instanceof String && StrUtil.isBlank((String) value) ? null : value;
    }

    /**
     * 判定值是否为裸日粒度（无时间部分）：是则按「含当日全天」解释.
     * <p>口径：字符串去空白后严格 {@code yyyy-MM-dd} 且为真实日期（{@code 2026-02-30}
     * 等非法日期不算、按字面处理不抛异常）；{@link java.sql.Date}/{@link java.time.LocalDate}
     * 纯日期类型（规范上无时间部分）视为裸日期；{@link java.util.Date} 是时间点、
     * 零点值可能是精确边界，不算；其余值一律 false 按字面处理.
     * <p>覆写点：子类可放宽/收窄口径（如支持更多日期格式，
     * 须同步覆写 {@link #nextDayString(Object)}）.
     *
     * @param value 待判断的值（非 null）
     * @return 视为裸日粒度返回 true
     */
    protected boolean isBareDate(Object value) {
        if (value instanceof String) {
            String text = ((String) value).trim();
            if (!BARE_DATE_PATTERN.matcher(text).matches()) { return false; }
            try {
                LocalDate.parse(text);
                return true;
            }
            catch (DateTimeParseException e) {
                // 形状像日期但不是真实日期（如 2026-02-30）：按字面处理，不抛异常
                return false;
            }
        }
        return value instanceof java.sql.Date || value instanceof LocalDate;
    }

    /**
     * 裸日期的次日（yyyy-MM-dd 字符串）：纯日期运算，不经 Date 转换、无时区干扰.
     * <p>与 {@link #isBareDate(Object)} 成对：覆写判定口径、放宽了可接受的值形态时，
     * 本方法的取值逻辑须同步覆写.
     *
     * @param value 裸日期值（isBareDate 判定为 true）
     * @return 次日的 yyyy-MM-dd 字符串
     */
    protected String nextDayString(Object value) {
        LocalDate date;
        if (value instanceof LocalDate) {
            date = (LocalDate) value;
        }
        else if (value instanceof java.sql.Date) {
            date = ((java.sql.Date) value).toLocalDate();
        }
        else {
            date = LocalDate.parse(((String) value).trim());
        }
        return date.plusDays(1).toString();
    }

}
