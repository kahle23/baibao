package baibao.db.jdbc.mybatisplus.field;

import kunlun.data.search.model.QueryCondition;
import kunlun.data.search.model.MatchType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.github.yulichang.wrapper.MPJLambdaWrapper;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.junit.BeforeClass;
import org.junit.Test;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Date;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/**
 * MyBatisPlusFieldQuerier 的纯内存测试（不依赖数据库，断言 wrapper 渲染出的 WHERE 条件片段与绑定参数）.
 * 覆盖：单表各匹配类型（含 @TableField 自定义列名）、值的判空跳过与 BETWEEN 退化、
 * 裸日粒度值的含当日全天解释（BETWEEN/EQ/LE/GT 改写、显式时间与非法值原样、纯日期类型）、
 * 防注入（未知字段/注入串跳过）、匹配类型宽松解析、多项按序 AND 追加、单项失败不中断、
 * resolveColumn 覆写（跨表）.
 * @author Kahle
 */
public class MyBatisPlusFieldQuerierTest {

    private final MyBatisPlusFieldQuerier querier = new MyBatisPlusFieldQuerier();

    @BeforeClass
    public static void initTableInfo() {
        // 生产环境由 Mapper 启动时注册实体元数据，纯内存测试环境手动初始化
        TableInfoHelper.initTableInfo(new MapperBuilderAssistant(new MybatisConfiguration(), ""), CondEntity.class);
    }


    // region ======== 匹配类型 → SQL 片段 ========

    @Test
    public void eqCondition() {
        MPJLambdaWrapper<CondEntity> wrapper = wrapper();
        boolean applied = querier.applyConditions(wrapper, CondEntity.class,
                Collections.singletonList(QueryCondition.of("status", "EQ", 1)), null);
        assertTrue(applied);
        assertEquals("status = #{ew.paramNameValuePairs.MPGENVAL1}", conditions(wrapper));
        assertEquals(1, wrapper.getParamNameValuePairs().get("MPGENVAL1"));
    }

    @Test
    public void compareConditions() {
        MPJLambdaWrapper<CondEntity> wrapper = wrapper();
        boolean applied = querier.applyConditions(wrapper, CondEntity.class,
                Arrays.asList(QueryCondition.of("status", "NE", 0),
                        QueryCondition.of("amount", "GT", "100"),
                        QueryCondition.of("amount", "GE", "100"),
                        QueryCondition.of("amount", "LT", "200"),
                        QueryCondition.of("amount", "LE", "200")), null);
        assertTrue(applied);
        assertEquals("status <> #{ew.paramNameValuePairs.MPGENVAL1}"
                + " AND amount > #{ew.paramNameValuePairs.MPGENVAL2}"
                + " AND amount >= #{ew.paramNameValuePairs.MPGENVAL3}"
                + " AND amount < #{ew.paramNameValuePairs.MPGENVAL4}"
                + " AND amount <= #{ew.paramNameValuePairs.MPGENVAL5}", conditions(wrapper));
    }

    @Test
    public void likeFamilyConditions() {
        MPJLambdaWrapper<CondEntity> wrapper = wrapper();
        boolean applied = querier.applyConditions(wrapper, CondEntity.class,
                Arrays.asList(QueryCondition.of("name", "LIKE", "张"),
                        QueryCondition.of("name", "NOT_LIKE", "李"),
                        QueryCondition.of("name", "LIKE_START", "王"),
                        QueryCondition.of("name", "LIKE_END", "赵")), null);
        assertTrue(applied);
        assertEquals("name LIKE #{ew.paramNameValuePairs.MPGENVAL1}"
                + " AND name NOT LIKE #{ew.paramNameValuePairs.MPGENVAL2}"
                + " AND name LIKE #{ew.paramNameValuePairs.MPGENVAL3}"
                + " AND name LIKE #{ew.paramNameValuePairs.MPGENVAL4}", conditions(wrapper));
        // % 的包裹位置：LIKE/NOT_LIKE 两端、前缀匹配在右端、后缀匹配在左端
        Map<String, Object> params = wrapper.getParamNameValuePairs();
        assertEquals("%张%", params.get("MPGENVAL1"));
        assertEquals("%李%", params.get("MPGENVAL2"));
        assertEquals("王%", params.get("MPGENVAL3"));
        assertEquals("%赵", params.get("MPGENVAL4"));
    }

    @Test
    public void inConditions() {
        MPJLambdaWrapper<CondEntity> wrapper = wrapper();
        boolean applied = querier.applyConditions(wrapper, CondEntity.class,
                Arrays.asList(QueryCondition.ofIn("status", "IN", Arrays.asList(1, 2)),
                        QueryCondition.ofIn("status", "NOT_IN", Collections.singletonList(3))), null);
        assertTrue(applied);
        assertEquals("status IN (#{ew.paramNameValuePairs.MPGENVAL1},#{ew.paramNameValuePairs.MPGENVAL2})"
                + " AND status NOT IN (#{ew.paramNameValuePairs.MPGENVAL3})", conditions(wrapper));
    }

    @Test
    public void nullTypeConditions() {
        MPJLambdaWrapper<CondEntity> wrapper = wrapper();
        boolean applied = querier.applyConditions(wrapper, CondEntity.class,
                Arrays.asList(QueryCondition.of("remark", "IS_NULL", null),
                        QueryCondition.of("name", "NOT_NULL", null)), null);
        assertTrue(applied);
        assertEquals("remark IS NULL AND name IS NOT NULL", conditions(wrapper));
    }

    @Test
    public void notEmptyOnStringPropertyAddsEmptyStringPredicate() {
        // String 属性：IS NOT NULL + <> ''（绑定参数是空串）
        MPJLambdaWrapper<CondEntity> wrapper = wrapper();
        boolean applied = querier.applyConditions(wrapper, CondEntity.class,
                Collections.singletonList(QueryCondition.of("name", "NOT_EMPTY", null)), null);
        assertTrue(applied);
        assertEquals("name IS NOT NULL AND name <> #{ew.paramNameValuePairs.MPGENVAL1}", conditions(wrapper));
        assertEquals("", wrapper.getParamNameValuePairs().get("MPGENVAL1"));
    }

    @Test
    public void notEmptyOnNonStringPropertyOnlyNullCheck() {
        // 非字符串属性没有"空串"概念：只加 IS NOT NULL
        MPJLambdaWrapper<CondEntity> wrapper = wrapper();
        boolean applied = querier.applyConditions(wrapper, CondEntity.class,
                Arrays.asList(QueryCondition.of("status", "NOT_EMPTY", null),
                        QueryCondition.of("amount", "NOT_EMPTY", null)), null);
        assertTrue(applied);
        assertEquals("status IS NOT NULL AND amount IS NOT NULL", conditions(wrapper));
        assertTrue(wrapper.getParamNameValuePairs().isEmpty());
    }

    @Test
    public void notEmptyIgnoresValueSlots() {
        // 无值型：传了 value 槽位也被忽略（绑定参数恒为空串，不取传入值）
        MPJLambdaWrapper<CondEntity> wrapper = wrapper();
        boolean applied = querier.applyConditions(wrapper, CondEntity.class,
                Collections.singletonList(QueryCondition.of("name", "NOT_EMPTY", "张")), null);
        assertTrue(applied);
        assertEquals("name IS NOT NULL AND name <> #{ew.paramNameValuePairs.MPGENVAL1}", conditions(wrapper));
        assertEquals("", wrapper.getParamNameValuePairs().get("MPGENVAL1"));
    }

    @Test
    public void notEmptyOnMappedColumnWithoutEntityPropertyOnlyNullCheck() {
        // 选项映射列在主实体上取不到对应属性（联表/虚拟列）：无法判定字符串与否，只加 IS NOT NULL
        Map<String, Object> options = new HashMap<>();
        options.put(MyBatisPlusColumnResolver.OPTION_COLUMN_MAPPING,
                Collections.singletonMap("payerName", "t1.payer_name"));
        MPJLambdaWrapper<CondEntity> wrapper = wrapper();
        boolean applied = querier.applyConditions(wrapper, CondEntity.class,
                Collections.singletonList(QueryCondition.of("payerName", "NOT_EMPTY", null)), options);
        assertTrue(applied);
        assertEquals("t1.payer_name IS NOT NULL", conditions(wrapper));
        assertTrue(wrapper.getParamNameValuePairs().isEmpty());
    }

    @Test
    public void betweenBothEnds() {
        // 裸日期上界按含当日全天解释（半开区间）；@TableField 自定义列名同时被验证
        MPJLambdaWrapper<CondEntity> wrapper = wrapper();
        boolean applied = querier.applyConditions(wrapper, CondEntity.class,
                Collections.singletonList(
                        QueryCondition.ofRange("createTime", "2026-01-01", "2026-12-31")), null);
        assertTrue(applied);
        assertEquals("create_time >= #{ew.paramNameValuePairs.MPGENVAL1}"
                + " AND create_time < #{ew.paramNameValuePairs.MPGENVAL2}", conditions(wrapper));
        assertEquals("2026-01-01", wrapper.getParamNameValuePairs().get("MPGENVAL1"));
        assertEquals("2027-01-01", wrapper.getParamNameValuePairs().get("MPGENVAL2"));
    }

    // endregion


    // region ======== BETWEEN 退化与值判空 ========

    @Test
    public void betweenDegradeToSingleSide() {
        // 仅开始端 → >=；仅结束端：裸日期按含当日全天解释 → < 次日
        MPJLambdaWrapper<CondEntity> wrapper = wrapper();
        querier.applyConditions(wrapper, CondEntity.class,
                Collections.singletonList(QueryCondition.ofRange("createTime", "2026-01-01", null)), null);
        assertEquals("create_time >= #{ew.paramNameValuePairs.MPGENVAL1}", conditions(wrapper));
        wrapper = wrapper();
        querier.applyConditions(wrapper, CondEntity.class,
                Collections.singletonList(QueryCondition.ofRange("createTime", null, "2026-12-31")), null);
        assertEquals("create_time < #{ew.paramNameValuePairs.MPGENVAL1}", conditions(wrapper));
        assertEquals("2027-01-01", wrapper.getParamNameValuePairs().get("MPGENVAL1"));
    }

    @Test
    public void blankValueSkipped() {
        // 单值 null / 空白字符串、集合空、区间两端皆空：全部跳过（IfExists 语义）
        MPJLambdaWrapper<CondEntity> wrapper = wrapper();
        List<QueryCondition> conditions = Arrays.asList(
                QueryCondition.of("name", "EQ", null),
                QueryCondition.of("name", "LIKE", "  "),
                QueryCondition.ofIn("status", "IN", new ArrayList<Object>()),
                QueryCondition.ofIn("status", "IN", null),
                QueryCondition.ofRange("createTime", null, null));
        assertFalse(querier.applyConditions(wrapper, CondEntity.class, conditions, null));
        assertEquals("", conditions(wrapper));
        assertTrue(wrapper.getParamNameValuePairs().isEmpty());
    }

    @Test
    public void sameFieldMultipleConditionsBothApplied() {
        // 同字段叠加多条（如 GE + LE 各传一条）：逐项追加，不合并不去重
        MPJLambdaWrapper<CondEntity> wrapper = wrapper();
        boolean applied = querier.applyConditions(wrapper, CondEntity.class,
                Arrays.asList(QueryCondition.of("amount", "GE", "100"),
                        QueryCondition.of("amount", "LE", "200")), null);
        assertTrue(applied);
        assertEquals("amount >= #{ew.paramNameValuePairs.MPGENVAL1} AND amount <= #{ew.paramNameValuePairs.MPGENVAL2}",
                conditions(wrapper));
    }

    // endregion


    // region ======== 裸日期「含当日全天」解释 ========

    @Test
    public void bareDateEndRewrittenToHalfOpenRange() {
        // 裸日期上界：同日起止 → 半开区间（>= 当日 AND < 次日），当日全天命中
        MPJLambdaWrapper<CondEntity> wrapper = wrapper();
        querier.applyConditions(wrapper, CondEntity.class,
                Collections.singletonList(QueryCondition.ofRange("createTime", "2026-11-20", "2026-11-20")), null);
        assertEquals("create_time >= #{ew.paramNameValuePairs.MPGENVAL1}"
                + " AND create_time < #{ew.paramNameValuePairs.MPGENVAL2}", conditions(wrapper));
        assertEquals("2026-11-20", wrapper.getParamNameValuePairs().get("MPGENVAL1"));
        assertEquals("2026-11-21", wrapper.getParamNameValuePairs().get("MPGENVAL2"));
        // 次日推算：跨月 / 跨年 / 闰年（仅上界形态，逐个验证；
        // ⚠️ MPJ wrapper 的参数表在 SQL 片段渲染时才落值，断言参数前必须先渲染一次）
        wrapper = wrapper();
        querier.applyConditions(wrapper, CondEntity.class,
                Collections.singletonList(QueryCondition.ofRange("createTime", null, "2026-02-28")), null);
        assertEquals("create_time < #{ew.paramNameValuePairs.MPGENVAL1}", conditions(wrapper));
        assertEquals("2026-03-01", wrapper.getParamNameValuePairs().get("MPGENVAL1"));
        wrapper = wrapper();
        querier.applyConditions(wrapper, CondEntity.class,
                Collections.singletonList(QueryCondition.ofRange("createTime", null, "2026-12-31")), null);
        assertEquals("create_time < #{ew.paramNameValuePairs.MPGENVAL1}", conditions(wrapper));
        assertEquals("2027-01-01", wrapper.getParamNameValuePairs().get("MPGENVAL1"));
        wrapper = wrapper();
        querier.applyConditions(wrapper, CondEntity.class,
                Collections.singletonList(QueryCondition.ofRange("createTime", null, "2028-02-29")), null);
        assertEquals("create_time < #{ew.paramNameValuePairs.MPGENVAL1}", conditions(wrapper));
        assertEquals("2028-03-01", wrapper.getParamNameValuePairs().get("MPGENVAL1"));
    }

    @Test
    public void explicitTimeEndAndDateObjectKeptLiteral() {
        // 显式带时间的上界（含 0 点整）与 java.util.Date 对象（零点也可能是精确边界）：字面原样
        MPJLambdaWrapper<CondEntity> wrapper = wrapper();
        querier.applyConditions(wrapper, CondEntity.class,
                Collections.singletonList(
                        QueryCondition.ofRange("createTime", "2026-01-01", "2026-12-31 00:00:00")), null);
        assertEquals("create_time BETWEEN #{ew.paramNameValuePairs.MPGENVAL1} AND #{ew.paramNameValuePairs.MPGENVAL2}",
                conditions(wrapper));
        wrapper = wrapper();
        querier.applyConditions(wrapper, CondEntity.class,
                Collections.singletonList(QueryCondition.ofRange("createTime", null, "2026-12-31 23:59:59")), null);
        assertEquals("create_time <= #{ew.paramNameValuePairs.MPGENVAL1}", conditions(wrapper));
        Date zeroPoint = new Date(0L);
        wrapper = wrapper();
        querier.applyConditions(wrapper, CondEntity.class,
                Collections.singletonList(QueryCondition.ofRange("createTime", null, zeroPoint)), null);
        assertEquals("create_time <= #{ew.paramNameValuePairs.MPGENVAL1}", conditions(wrapper));
        assertSame(zeroPoint, wrapper.getParamNameValuePairs().get("MPGENVAL1"));
    }

    @Test
    public void invalidDateValuesKeptLiteralNoThrow() {
        // 形状不对或非法日期（2月30、13月、位数不足、斜杠、紧凑、纯文本）：不抛异常，全部按字面 <= 落地
        MPJLambdaWrapper<CondEntity> wrapper = wrapper();
        List<Object> badValues = Arrays.<Object>asList(
                "2026-02-30", "2026-13-01", "2026-1-1", "2026/11/20", "20261120", "abc");
        List<QueryCondition> conditions = new ArrayList<QueryCondition>();
        for (Object end : badValues) {
            conditions.add(QueryCondition.ofRange("createTime", null, end));
        }
        assertTrue(querier.applyConditions(wrapper, CondEntity.class, conditions, null));
        // 先渲染 SQL（参数表惰性落值），再逐个断言绑定值原样未动
        assertTrue(conditions(wrapper).replace(" ", "").split("AND").length == 6);
        for (int i = 0; i < badValues.size(); i++) {
            assertEquals(badValues.get(i), wrapper.getParamNameValuePairs().get("MPGENVAL" + (i + 1)));
        }
    }

    @Test
    public void bareDateSingleValueComparisons() {
        // EQ/LE/GT 的裸日期一并改写；GE/LT 字面即语义不动
        MPJLambdaWrapper<CondEntity> wrapper = wrapper();
        querier.applyConditions(wrapper, CondEntity.class,
                Collections.singletonList(QueryCondition.of("createTime", "EQ", "2026-11-20")), null);
        assertEquals("create_time >= #{ew.paramNameValuePairs.MPGENVAL1}"
                + " AND create_time < #{ew.paramNameValuePairs.MPGENVAL2}", conditions(wrapper));
        assertEquals("2026-11-20", wrapper.getParamNameValuePairs().get("MPGENVAL1"));
        assertEquals("2026-11-21", wrapper.getParamNameValuePairs().get("MPGENVAL2"));
        wrapper = wrapper();
        querier.applyConditions(wrapper, CondEntity.class,
                Collections.singletonList(QueryCondition.of("createTime", "LE", "2026-11-20")), null);
        assertEquals("create_time < #{ew.paramNameValuePairs.MPGENVAL1}", conditions(wrapper));
        assertEquals("2026-11-21", wrapper.getParamNameValuePairs().get("MPGENVAL1"));
        wrapper = wrapper();
        querier.applyConditions(wrapper, CondEntity.class,
                Collections.singletonList(QueryCondition.of("createTime", "GT", "2026-11-20")), null);
        assertEquals("create_time >= #{ew.paramNameValuePairs.MPGENVAL1}", conditions(wrapper));
        assertEquals("2026-11-21", wrapper.getParamNameValuePairs().get("MPGENVAL1"));
        // GE/LT：裸日期字面即语义（>= 含当日 0 点起 / < 不含当日），不改写
        wrapper = wrapper();
        querier.applyConditions(wrapper, CondEntity.class,
                Collections.singletonList(QueryCondition.of("createTime", "GE", "2026-11-20")), null);
        assertEquals("create_time >= #{ew.paramNameValuePairs.MPGENVAL1}", conditions(wrapper));
        assertEquals("2026-11-20", wrapper.getParamNameValuePairs().get("MPGENVAL1"));
        wrapper = wrapper();
        querier.applyConditions(wrapper, CondEntity.class,
                Collections.singletonList(QueryCondition.of("createTime", "LT", "2026-11-20")), null);
        assertEquals("create_time < #{ew.paramNameValuePairs.MPGENVAL1}", conditions(wrapper));
        assertEquals("2026-11-20", wrapper.getParamNameValuePairs().get("MPGENVAL1"));
    }

    @Test
    public void eqExplicitTimeAndNonDateValueUntouched() {
        // EQ 显式带时间 / 非日期值：字面原样（带时间 = 精确时刻，是需要字面匹配时的通道）
        MPJLambdaWrapper<CondEntity> wrapper = wrapper();
        querier.applyConditions(wrapper, CondEntity.class,
                Collections.singletonList(QueryCondition.of("createTime", "EQ", "2026-11-20 00:00:00")), null);
        assertEquals("create_time = #{ew.paramNameValuePairs.MPGENVAL1}", conditions(wrapper));
        wrapper = wrapper();
        querier.applyConditions(wrapper, CondEntity.class,
                Collections.singletonList(QueryCondition.of("name", "EQ", "张三")), null);
        assertEquals("name = #{ew.paramNameValuePairs.MPGENVAL1}", conditions(wrapper));
        assertEquals("张三", wrapper.getParamNameValuePairs().get("MPGENVAL1"));
        // 判定按值形状、不看列：文本列上 EQ 裸日期同样改写为当日区间（列类型不可知是本设计的前提）
        wrapper = wrapper();
        querier.applyConditions(wrapper, CondEntity.class,
                Collections.singletonList(QueryCondition.of("name", "EQ", "2026-11-20")), null);
        assertEquals("name >= #{ew.paramNameValuePairs.MPGENVAL1}"
                + " AND name < #{ew.paramNameValuePairs.MPGENVAL2}", conditions(wrapper));
        assertEquals("2026-11-20", wrapper.getParamNameValuePairs().get("MPGENVAL1"));
        assertEquals("2026-11-21", wrapper.getParamNameValuePairs().get("MPGENVAL2"));
    }

    @Test
    public void pureDateTypesTreatedAsBareDate() {
        // java.sql.Date / LocalDate：规范上无时间部分 → 视为裸日期（java.util.Date 不在其列，见上）
        MPJLambdaWrapper<CondEntity> wrapper = wrapper();
        querier.applyConditions(wrapper, CondEntity.class,
                Collections.singletonList(
                        QueryCondition.ofRange("createTime", null, java.sql.Date.valueOf("2026-11-20"))), null);
        assertEquals("create_time < #{ew.paramNameValuePairs.MPGENVAL1}", conditions(wrapper));
        assertEquals("2026-11-21", wrapper.getParamNameValuePairs().get("MPGENVAL1"));
        wrapper = wrapper();
        querier.applyConditions(wrapper, CondEntity.class,
                Collections.singletonList(
                        QueryCondition.of("createTime", "EQ", LocalDate.of(2026, 11, 20))), null);
        assertEquals("create_time >= #{ew.paramNameValuePairs.MPGENVAL1}"
                + " AND create_time < #{ew.paramNameValuePairs.MPGENVAL2}", conditions(wrapper));
        assertEquals(LocalDate.of(2026, 11, 20), wrapper.getParamNameValuePairs().get("MPGENVAL1"));
        assertEquals("2026-11-21", wrapper.getParamNameValuePairs().get("MPGENVAL2"));
    }

    // endregion


    // region ======== 防注入：未知字段/注入串/未知类型跳过 ========

    @Test
    public void unknownFieldSkipped() {
        MPJLambdaWrapper<CondEntity> wrapper = wrapper();
        assertFalse(querier.applyConditions(wrapper, CondEntity.class,
                Collections.singletonList(QueryCondition.of("notExist", "EQ", 1)), null));
        assertEquals("", conditions(wrapper));
    }

    @Test
    public void injectionAttemptSkipped() {
        // 非实体属性一律不进 SQL（防 SQL 注入）
        MPJLambdaWrapper<CondEntity> wrapper = wrapper();
        for (String evil : Arrays.asList("id; DROP TABLE tb_cond", "id) UNION SELECT 1", "id--")) {
            assertFalse(querier.applyConditions(wrapper, CondEntity.class,
                    Collections.singletonList(QueryCondition.of(evil, "EQ", 1)), null));
            assertEquals("", conditions(wrapper));
        }
    }

    @Test
    public void existFalseFieldNotConditionable() {
        // @TableField(exist = false) 的字段不是真实列，不允许参与条件
        MPJLambdaWrapper<CondEntity> wrapper = wrapper();
        assertFalse(querier.applyConditions(wrapper, CondEntity.class,
                Collections.singletonList(QueryCondition.of("virtualField", "EQ", 1)), null));
        assertEquals("", conditions(wrapper));
    }

    @Test
    public void unknownMatchTypeSkipped() {
        MPJLambdaWrapper<CondEntity> wrapper = wrapper();
        assertFalse(querier.applyConditions(wrapper, CondEntity.class,
                Collections.singletonList(QueryCondition.of("name", "garbage", 1)), null));
        assertEquals("", conditions(wrapper));
    }

    @Test
    public void singleBadItemSkippedButOthersApplied() {
        // 单项解析失败只跳过该项，不中断其余项
        MPJLambdaWrapper<CondEntity> wrapper = wrapper();
        boolean applied = querier.applyConditions(wrapper, CondEntity.class,
                Arrays.asList(QueryCondition.of("notExist", "EQ", 1),
                        QueryCondition.of("name", "EQ", "张")), null);
        assertTrue(applied);
        assertEquals("name = #{ew.paramNameValuePairs.MPGENVAL1}", conditions(wrapper));
    }

    // endregion


    // region ======== 宽松解析与空参 ========

    @Test
    public void matchTypeLenientParse() {
        assertEquals("name = #{ew.paramNameValuePairs.MPGENVAL1}", applyForMatchType("eq"));
        assertEquals("name = #{ew.paramNameValuePairs.MPGENVAL1}", applyForMatchType(" EQ "));
        assertEquals("name = #{ew.paramNameValuePairs.MPGENVAL1}", applyForMatchType("equals"));
        assertEquals("name <> #{ew.paramNameValuePairs.MPGENVAL1}", applyForMatchType("NEQ"));
        assertEquals("name NOT LIKE #{ew.paramNameValuePairs.MPGENVAL1}", applyForMatchType("not_like"));
        assertEquals("name NOT LIKE #{ew.paramNameValuePairs.MPGENVAL1}", applyForMatchType("NotLike"));
        assertEquals("name LIKE #{ew.paramNameValuePairs.MPGENVAL1}", applyForMatchType("like-start"));
        assertEquals("create_time >= #{ew.paramNameValuePairs.MPGENVAL1}", applyForMatchType("range"));
    }

    @Test
    public void blankInputsReturnFalse() {
        assertFalse(querier.applyConditions(null, CondEntity.class,
                Collections.singletonList(QueryCondition.of("name", "EQ", 1)), null));
        assertFalse(querier.applyConditions(wrapper(), null,
                Collections.singletonList(QueryCondition.of("name", "EQ", 1)), null));
        assertFalse(querier.applyConditions(wrapper(), CondEntity.class, null, null));
        assertFalse(querier.applyConditions(wrapper(), CondEntity.class,
                Collections.<QueryCondition>emptyList(), null));
        // 空白字段名与 null 项被跳过
        assertFalse(querier.applyConditions(wrapper(), CondEntity.class,
                Arrays.asList(null, QueryCondition.of("  ", "EQ", 1)), null));
        // 非支持类型的目标被直接拒绝（与排序器同款防御，抛参数异常而非静默忽略）
        try {
            querier.applyConditions("not-a-wrapper", CondEntity.class,
                    Collections.singletonList(QueryCondition.of("name", "EQ", 1)), null);
            fail("不支持的目标类型应该抛 IllegalArgumentException");
        }
        catch (IllegalArgumentException ignored) { }
    }

    // endregion


    // region ======== 命名选项映射与 resolveColumn 覆写 ========

    @Test
    public void optionMappingForVirtualColumn() {
        // 库里没有 unpaidAmount 这一列（是算出来的）：通用参数传入映射放行列表达式
        Map<String, Object> options = new HashMap<>();
        options.put(MyBatisPlusColumnResolver.OPTION_COLUMN_MAPPING,
                Collections.singletonMap("unpaidAmount", "(total_amount - paid_amount)"));
        MPJLambdaWrapper<CondEntity> wrapper = wrapper();
        boolean applied = querier.applyConditions(wrapper, CondEntity.class,
                Arrays.asList(QueryCondition.of("unpaidAmount", "GT", "100"),
                        QueryCondition.of("name", "EQ", "张")), options);
        assertTrue(applied);
        // 命名映射命中即用（GT 是 > ，表达式原样进 SQL），实体字段仍走自动白名单，两者混用
        assertEquals("(total_amount - paid_amount) > #{ew.paramNameValuePairs.MPGENVAL1}"
                + " AND name = #{ew.paramNameValuePairs.MPGENVAL2}", conditions(wrapper));
    }

    @Test
    public void resolveColumnOverrideForJoinField() {
        // 业务覆写 resolveColumn 放行列表达式（消歧/虚拟列），未识别的字段仍走默认白名单
        MyBatisPlusFieldQuerier joinQuerier = new MyBatisPlusFieldQuerier() {
            @Override
            protected String resolveColumn(MPJLambdaWrapper<?> wrapper, Class<?> entityClass, String field) {
                if ("payerName".equals(field)) { return "t1.payer_name"; }
                return super.resolveColumn(wrapper, entityClass, field);
            }
        };
        MPJLambdaWrapper<CondEntity> wrapper = wrapper();
        boolean applied = joinQuerier.applyConditions(wrapper, CondEntity.class,
                Arrays.asList(QueryCondition.of("payerName", "EQ", "张"),
                        QueryCondition.of("name", "LIKE", "李")), null);
        assertTrue(applied);
        assertEquals("t1.payer_name = #{ew.paramNameValuePairs.MPGENVAL1}"
                + " AND name LIKE #{ew.paramNameValuePairs.MPGENVAL2}", conditions(wrapper));
        // 主实体白名单仍生效：未知字段依旧被拒绝
        assertFalse(joinQuerier.applyConditions(wrapper(), CondEntity.class,
                Collections.singletonList(QueryCondition.of("notExist", "EQ", 1)), null));
    }

    // endregion


    private static MPJLambdaWrapper<CondEntity> wrapper() {

        return new MPJLambdaWrapper<>();
    }

    /**
     * 渲染出的 WHERE 条件片段（归一化空白与外层圆括号，参数按绑定名占位）.
     */
    private static String conditions(MPJLambdaWrapper<?> wrapper) {
        String sql = wrapper.getExpression().getNormal().getSqlSegment();
        if (sql == null) { return ""; }
        sql = sql.replaceAll("\\s+", " ").trim();
        // 渲染结果整体包裹一层圆括号，归一化掉，只保留条件本体
        if (sql.startsWith("(") && sql.endsWith(")")) {
            sql = sql.substring(1, sql.length() - 1).trim();
        }
        return sql;
    }

    private String applyForMatchType(String matchType) {
        MPJLambdaWrapper<CondEntity> wrapper = wrapper();
        QueryCondition condition = QueryCondition.of("name", matchType, "张");
        if (MatchType.BETWEEN == MatchType.of(matchType)) {
            // range 别名走区间槽位（仅开始端，渲染为 >=）
            condition = QueryCondition.ofRange("createTime", "2026-01-01", null);
        }
        assertTrue(querier.applyConditions(wrapper, CondEntity.class,
                Collections.singletonList(condition), null));

        return conditions(wrapper);
    }


    // region ======== 测试用类型 ========

    @TableName("tb_cond")
    public static class CondEntity {
        @TableId
        private Long id;
        private String name;
        private Integer status;
        private BigDecimal amount;
        private String remark;
        @TableField("create_time")
        private Date createTime;
        @TableField(exist = false)
        private String virtualField;

        public Long getId() { return id; }
        public void setId(Long id) { this.id = id; }
        public String getName() { return name; }
        public void setName(String name) { this.name = name; }
        public Integer getStatus() { return status; }
        public void setStatus(Integer status) { this.status = status; }
        public BigDecimal getAmount() { return amount; }
        public void setAmount(BigDecimal amount) { this.amount = amount; }
        public String getRemark() { return remark; }
        public void setRemark(String remark) { this.remark = remark; }
        public Date getCreateTime() { return createTime; }
        public void setCreateTime(Date createTime) { this.createTime = createTime; }
        public String getVirtualField() { return virtualField; }
        public void setVirtualField(String virtualField) { this.virtualField = virtualField; }
    }

    // endregion

}
