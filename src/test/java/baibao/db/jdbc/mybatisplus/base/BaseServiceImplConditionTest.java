package baibao.db.jdbc.mybatisplus.base;

import baibao.common.dto.base.BaseQuery;
import baibao.data.paging.support.PageHelperResultProcessor;
import kunlun.data.search.model.QueryCondition;
import baibao.db.jdbc.mybatisplus.field.MyBatisPlusColumnResolver;
import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.conditions.Wrapper;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import com.github.yulichang.base.MPJBaseMapper;
import com.github.yulichang.wrapper.MPJLambdaWrapper;
import kunlun.common.Page;
import kunlun.data.validation.support.javax.ValidationUtil;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.junit.Before;
import org.junit.BeforeClass;
import org.junit.Test;

import javax.validation.ConstraintViolation;
import javax.validation.Validation;
import javax.validation.ValidationException;
import javax.validation.Validator;
import javax.validation.metadata.BeanDescriptor;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Date;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

/**
 * BaseServiceImpl 查询条件的纯内存集成测试（不依赖数据库，覆写 list/count 捕获 wrapper）.
 * 覆盖：queryPage/queryCount/queryScrollPage 三入口统一挂载 conditions（与
 * buildQueryWrapper 手写条件 AND 叠加）、未传条件时行为不变、未知字段跳过不抛异常、
 * applyConditions 覆写接入自定义列映射.
 * @author Kahle
 */
public class BaseServiceImplConditionTest {

    private CondServiceImpl service;

    @BeforeClass
    public static void initTableInfo() {
        try {
            ValidationUtil.setValidator(Validation.buildDefaultValidatorFactory().getValidator());
        }
        catch (ValidationException e) {
            // 测试类路径没有 Bean Validation 实现时用空实现兜底（测试参数本身没有约束注解）
            ValidationUtil.setValidator(new EmptyValidator());
        }
        // queryPage 的结果统一走 PageUtil.handleResult（SPI），测试环境注册 PageHelper 实现
        kunlun.util.PageUtil.setPageResultProcessor(new PageHelperResultProcessor());
        // 生产环境由 Mapper 启动时注册实体元数据，纯内存测试环境手动初始化
        TableInfoHelper.initTableInfo(new MapperBuilderAssistant(new MybatisConfiguration(), ""), CondTestEntity.class);
    }

    @Before
    public void setUp() {
        service = new CondServiceImpl();
        service.dbList.add(entity(1L));
    }


    // region ======== 三入口统一挂载 ========

    @Test
    public void queryPageAppliesConditions() {
        TestQuery query = new TestQuery();
        query.setPaged(false);
        query.setConditions(Arrays.asList(
                QueryCondition.of("name", "LIKE", "张"),
                QueryCondition.ofRange("createTime", "2026-01-01", "2026-12-31"),
                QueryCondition.ofIn("status", "IN", Arrays.asList(1, 2))));
        Page<CondTestResult> page = service.queryPage(query);
        assertNotNull(page);
        // 动态条件与 buildQueryWrapper 的手写条件（deleted = 0）AND 叠加，顺序：手写在前；
        // createTime 裸日期上界按含当日全天解释（半开区间 >= 起 AND < 次日）
        assertEquals("deleted = #{ew.paramNameValuePairs.VAL}"
                + " AND name LIKE #{ew.paramNameValuePairs.VAL}"
                + " AND create_time >= #{ew.paramNameValuePairs.VAL} AND create_time < #{ew.paramNameValuePairs.VAL}"
                + " AND status IN (#{ew.paramNameValuePairs.VAL},#{ew.paramNameValuePairs.VAL})",
                conditions(service.lastListWrapper));
        // 值全部经参数绑定传递（like 的值自动包 %；上界绑定次日 2027-01-01；paramNameValuePairs 无序，按集合比对）
        List<Object> boundValues = new ArrayList<>(service.lastListWrapper.getParamNameValuePairs().values());
        assertEquals(6, boundValues.size());
        assertTrue(boundValues.containsAll(Arrays.<Object>asList(0, "%张%", "2026-01-01", "2027-01-01", 1, 2)));
    }

    @Test
    public void queryCountAppliesConditions() {
        // total 一致性：queryCount 与 queryPage 同口径挂载动态条件
        TestQuery query = new TestQuery();
        query.setConditions(Collections.singletonList(QueryCondition.of("status", "EQ", 1)));
        service.queryCount(query);
        assertEquals("deleted = #{ew.paramNameValuePairs.VAL} AND status = #{ew.paramNameValuePairs.VAL}",
                conditions(service.lastCountWrapper));
    }

    @Test
    public void queryScrollPageAppliesConditions() {
        TestQuery query = new TestQuery();
        query.setScrollId("100");
        query.setConditions(Collections.singletonList(QueryCondition.of("name", "EQ", "张")));
        service.queryScrollPage(query, CondTestEntity::getId);
        // 动态条件与滚动条件（t.id < + orderByDesc，lt 仅在传入滚动ID 时拼接）共存
        assertEquals("deleted = #{ew.paramNameValuePairs.VAL} AND name = #{ew.paramNameValuePairs.VAL}"
                + " AND t.id < #{ew.paramNameValuePairs.VAL}", conditions(service.lastListWrapper));
        assertEquals("t.id DESC", service.lastListWrapper.getExpression().getOrderBy().getSqlSegment()
                .replace("ORDER BY", "").trim());
    }

    // endregion


    // region ======== 边界行为 ========

    @Test
    public void queryPageWithoutConditionsUnchanged() {
        // 未传条件时行为不变：只有手写条件
        TestQuery query = new TestQuery();
        query.setPaged(false);
        service.queryPage(query);
        assertEquals("deleted = #{ew.paramNameValuePairs.VAL}", conditions(service.lastListWrapper));
    }

    @Test
    public void queryPageSkipsUnknownQueryCondition() {
        // 未知字段/注入串跳过该项并告警，不抛异常，不影响其余条件
        TestQuery query = new TestQuery();
        query.setPaged(false);
        query.setConditions(Arrays.asList(
                QueryCondition.of("notExist", "EQ", 1),
                QueryCondition.of("id; DROP TABLE tb_cond", "EQ", 1),
                QueryCondition.of("name", "EQ", "张")));
        service.queryPage(query);
        assertEquals("deleted = #{ew.paramNameValuePairs.VAL} AND name = #{ew.paramNameValuePairs.VAL}",
                conditions(service.lastListWrapper));
    }

    @Test
    public void queryListAppliesConditionsViaQueryPage() {
        // queryList 走 queryPage，条件同样生效，且入参 query 不被就地修改
        TestQuery query = new TestQuery();
        query.setConditions(Collections.singletonList(QueryCondition.of("name", "EQ", "张")));
        List<CondTestResult> list = service.queryList(query);
        assertNotNull(list);
        assertEquals("deleted = #{ew.paramNameValuePairs.VAL} AND name = #{ew.paramNameValuePairs.VAL}",
                conditions(service.lastListWrapper));
        assertEquals(1, query.getConditions().size());
    }

    // endregion


    // region ======== 业务定制：覆写 applyConditions ========

    @Test
    public void applyConditionsOverrideWithColumnMapping() {
        // 业务覆写 applyConditions 补充"字段名 → 列表达式"映射：虚拟列/跨表消歧放行
        final Map<String, String> condExprMap = new HashMap<>();
        condExprMap.put("unpaidAmount", "(total_amount - paid_amount)");
        CondServiceImpl custom = new CondServiceImpl() {
            @Override
            protected boolean applyConditions(MPJLambdaWrapper<CondTestEntity> wrapper, Class<?> entityClass,
                    List<QueryCondition> conditions, Map<String, Object> options) {
                if (options == null || options.isEmpty()) {
                    options = Collections.<String, Object>singletonMap(
                            MyBatisPlusColumnResolver.OPTION_COLUMN_MAPPING, condExprMap);
                }
                return super.applyConditions(wrapper, entityClass, conditions, options);
            }
        };
        TestQuery query = new TestQuery();
        query.setPaged(false);
        query.setConditions(Arrays.asList(
                QueryCondition.of("unpaidAmount", "GT", "100"),
                QueryCondition.of("name", "EQ", "张")));
        custom.queryPage(query);
        assertEquals("deleted = #{ew.paramNameValuePairs.VAL}"
                + " AND (total_amount - paid_amount) > #{ew.paramNameValuePairs.VAL}"
                + " AND name = #{ew.paramNameValuePairs.VAL}", conditions(custom.lastListWrapper));
    }

    // endregion


    private static CondTestEntity entity(Long id) {
        CondTestEntity entity = new CondTestEntity();
        entity.setId(id);
        entity.setName("name-" + id);
        entity.setStatus(1);
        entity.setAmount(new BigDecimal("99"));
        return entity;
    }

    /**
     * 渲染出的 WHERE 条件片段（归一化空白、外层圆括号与参数绑定序号）.
     */
    private static String conditions(MPJLambdaWrapper<?> wrapper) {
        String sql = wrapper.getExpression().getNormal().getSqlSegment();
        if (sql == null) { return ""; }
        sql = sql.replaceAll("\\s+", " ").trim();
        if (sql.startsWith("(") && sql.endsWith(")")) {
            sql = sql.substring(1, sql.length() - 1).trim();
        }
        return sql.replaceAll("MPGENVAL\\d+", "VAL");
    }


    // region ======== 测试用类型 ========

    @TableName("tb_cond_test")
    public static class CondTestEntity {
        @TableId
        private Long id;
        private String name;
        private Integer status;
        private BigDecimal amount;
        @TableField("create_time")
        private Date createTime;

        public Long getId() { return id; }
        public void setId(Long id) { this.id = id; }
        public String getName() { return name; }
        public void setName(String name) { this.name = name; }
        public Integer getStatus() { return status; }
        public void setStatus(Integer status) { this.status = status; }
        public BigDecimal getAmount() { return amount; }
        public void setAmount(BigDecimal amount) { this.amount = amount; }
        public Date getCreateTime() { return createTime; }
        public void setCreateTime(Date createTime) { this.createTime = createTime; }
    }

    public static class CondTestResult {
        private Long id;
        private String name;
        private Integer status;

        public Long getId() { return id; }
        public void setId(Long id) { this.id = id; }
        public String getName() { return name; }
        public void setName(String name) { this.name = name; }
        public Integer getStatus() { return status; }
        public void setStatus(Integer status) { this.status = status; }
    }

    public static class TestQuery extends BaseQuery {

    }

    public interface TestMapper extends MPJBaseMapper<CondTestEntity> {
    }

    static class CondServiceImpl
            extends BaseServiceImpl<TestMapper, CondTestEntity, Object, Object, TestQuery, CondTestResult> {

        final List<CondTestEntity> dbList = new ArrayList<>();
        MPJLambdaWrapper<CondTestEntity> lastListWrapper;
        MPJLambdaWrapper<CondTestEntity> lastCountWrapper;

        @Override
        public List<CondTestEntity> list(Wrapper<CondTestEntity> queryWrapper) {
            if (queryWrapper instanceof MPJLambdaWrapper) {
                lastListWrapper = (MPJLambdaWrapper<CondTestEntity>) queryWrapper;
            }
            return new ArrayList<>(dbList);
        }

        @Override
        public long count(Wrapper<CondTestEntity> queryWrapper) {
            if (queryWrapper instanceof MPJLambdaWrapper) {
                lastCountWrapper = (MPJLambdaWrapper<CondTestEntity>) queryWrapper;
            }
            return 0L;
        }

        @Override
        protected MPJLambdaWrapper<CondTestEntity> buildQueryWrapper(TestQuery query) {
            // 模拟业务手写条件：动态条件与之 AND 叠加
            return new MPJLambdaWrapper<CondTestEntity>().eq("deleted", 0);
        }

        @Override
        protected void processData(TestQuery query, List<CondTestResult> data) { }
    }

    private static class EmptyValidator implements Validator {

        @Override
        public <T> Set<ConstraintViolation<T>> validate(T object, Class<?>... groups) {
            return Collections.emptySet();
        }

        @Override
        public <T> Set<ConstraintViolation<T>> validateProperty(T object, String propertyName, Class<?>... groups) {
            return Collections.emptySet();
        }

        @Override
        public <T> Set<ConstraintViolation<T>> validateValue(Class<T> beanType, String propertyName, Object value, Class<?>... groups) {
            return Collections.emptySet();
        }

        @Override
        public BeanDescriptor getConstraintsForClass(Class<?> clazz) {
            return null;
        }

        @Override
        public <U> U unwrap(Class<U> type) {
            return null;
        }

        @Override
        public javax.validation.executable.ExecutableValidator forExecutables() {
            return null;
        }
    }

    // endregion

}
