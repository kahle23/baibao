package baibao.data.search;

import baibao.db.jdbc.mybatisplus.field.MyBatisPlusFieldSorter;
import baibao.db.jdbc.mybatisplus.field.MyBatisPlusFieldQuerier;
import baibao.db.jdbc.mybatisplus.field.MyBatisPlusColumnResolver;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.github.yulichang.wrapper.MPJLambdaWrapper;
import kunlun.data.search.Querier;
import kunlun.data.search.SearchUtil;
import kunlun.data.search.Sorter;
import kunlun.data.search.model.QueryCondition;
import kunlun.data.search.model.SortField;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.junit.BeforeClass;
import org.junit.Test;

import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/**
 * SearchUtil 门面的纯内存测试（不依赖数据库）.
 * 覆盖：Sorter/Querier 两族各自独立——SPI 发现多实现、按查询目标类型路由（supports）、
 * 空参数快速返回、无人支持时告警忽略、register/unregister 生命周期、按实现类确定性获取.
 * @author Kahle
 */
public class SearchUtilTest {

    @BeforeClass
    public static void initTableInfo() {
        // 路由到 MyBatis-Plus 实现时需要实体的 TableInfo 缓存（生产环境由 Mapper 启动时注册）
        TableInfoHelper.initTableInfo(new MapperBuilderAssistant(new MybatisConfiguration(), ""), RouteEntity.class);
    }


    // region ======== Sorter 族：SPI 发现与路由 ========

    @Test
    public void spiFoundMyBatisPlusSorter() {
        List<Sorter> sorters = SearchUtil.getSorters();
        boolean found = false;
        for (Sorter sorter : sorters) {
            if (sorter instanceof MyBatisPlusFieldSorter) { found = true; }
        }
        // 测试类路径含 META-INF/services/kunlun.data.search.Sorter，SPI 应能发现 MyBatis-Plus 实现
        assertTrue("registered=" + sorters, found);
    }

    @Test
    public void applySortRoutesBySupports() {
        MPJLambdaWrapper<RouteEntity> wrapper = new MPJLambdaWrapper<>();
        boolean applied = SearchUtil.applySort(wrapper, RouteEntity.class,
                Collections.singletonList(SortField.of("name", "desc")));
        assertTrue(applied);
        assertEquals("name DESC", orderBySegment(wrapper));
    }

    @Test
    public void applySortArgsPassedThrough() {
        // 通用选项（命名选项包）经门面透传：MyBatis-Plus 实现约定 OPTION_COLUMN_MAPPING 对应的 Map 为自定义列映射
        Map<String, Object> options = new HashMap<>() ;
        options.put(MyBatisPlusColumnResolver.OPTION_COLUMN_MAPPING,
                Collections.singletonMap("name", "custom_name"));
        MPJLambdaWrapper<RouteEntity> wrapper = new MPJLambdaWrapper<>();
        boolean applied = SearchUtil.applySort(wrapper, RouteEntity.class,
                Collections.singletonList(SortField.of("name", "desc")), options);
        assertTrue(applied);
        assertEquals("custom_name DESC", orderBySegment(wrapper));
    }

    @Test
    public void unsupportedSortTargetWarnedAndIgnored() {
        // 没有实现支持该排序目标时告警并忽略，不抛异常
        assertFalse(SearchUtil.applySort("not-a-sort-target", RouteEntity.class,
                Collections.singletonList(SortField.of("name", "asc"))));
    }

    // endregion


    // region ======== Querier 族：SPI 发现与路由（与 Sorter 族对称） ========

    @Test
    public void spiFoundMyBatisPlusQuerier() {
        List<Querier> queriers = SearchUtil.getQueriers();
        boolean found = false;
        for (Querier querier : queriers) {
            if (querier instanceof MyBatisPlusFieldQuerier) { found = true; }
        }
        // 测试类路径含 META-INF/services/kunlun.data.search.Querier，SPI 应能发现 MyBatis-Plus 实现
        assertTrue("registered=" + queriers, found);
    }

    @Test
    public void applyConditionsRoutesBySupports() {
        MPJLambdaWrapper<RouteEntity> wrapper = new MPJLambdaWrapper<>();
        boolean applied = SearchUtil.applyConditions(wrapper, RouteEntity.class,
                Collections.singletonList(QueryCondition.of("name", "EQ", "张")));
        assertTrue(applied);
        assertEquals("name = #{ew.paramNameValuePairs.MPGENVAL1}", conditions(wrapper));
    }

    @Test
    public void unsupportedConditionsTargetWarnedAndIgnored() {
        // 没有实现支持该查询目标时告警并忽略，不抛异常
        assertFalse(SearchUtil.applyConditions("not-a-query-target", RouteEntity.class,
                Collections.singletonList(QueryCondition.of("name", "EQ", "张"))));
    }

    // endregion


    // region ======== 空参数快速返回 ========

    @Test
    public void blankParamsReturnFalse() {
        assertFalse(SearchUtil.applySort(new MPJLambdaWrapper<RouteEntity>(), RouteEntity.class, null));
        assertFalse(SearchUtil.applySort(new MPJLambdaWrapper<RouteEntity>(), RouteEntity.class,
                Collections.<SortField>emptyList()));
        assertFalse(SearchUtil.applySort(null, RouteEntity.class,
                Collections.singletonList(SortField.of("name", "asc"))));
        assertFalse(SearchUtil.applyConditions(new MPJLambdaWrapper<RouteEntity>(), RouteEntity.class, null));
        assertFalse(SearchUtil.applyConditions(new MPJLambdaWrapper<RouteEntity>(), RouteEntity.class,
                Collections.<QueryCondition>emptyList()));
        assertFalse(SearchUtil.applyConditions(null, RouteEntity.class,
                Collections.singletonList(QueryCondition.of("name", "EQ", "张"))));
    }

    // endregion


    // region ======== 注册生命周期与路由唯一性 ========

    @Test
    public void multiSorterMatchThrowsAndRecoverAfterUnregister() {
        RecordingSorter recorder = new RecordingSorter();
        SearchUtil.registerSorter(recorder);
        try {
            // 同一排序目标出现两个激活的实现（SPI 的 MP 实现 + recorder）是注册表状态冲突，直接报错
            try {
                SearchUtil.applySort(new MPJLambdaWrapper<RouteEntity>(), RouteEntity.class,
                        Collections.singletonList(SortField.of("name", "asc")));
                fail("多命中应该抛 IllegalStateException");
            }
            catch (IllegalStateException ignored) { }
        }
        finally {
            SearchUtil.unregisterSorter(recorder.getClass());
        }
        // 注销冗余实现后恢复单命中，正常路由到 MyBatis-Plus 实现
        MPJLambdaWrapper<RouteEntity> wrapper = new MPJLambdaWrapper<>();
        assertTrue(SearchUtil.applySort(wrapper, RouteEntity.class,
                Collections.singletonList(SortField.of("name", "asc"))));
        assertEquals("name ASC", orderBySegment(wrapper));
    }

    @Test
    public void multiQuerierMatchThrowsAndRecoverAfterUnregister() {
        RecordingQuerier recorder = new RecordingQuerier();
        SearchUtil.registerQuerier(recorder);
        try {
            // 同一查询目标出现两个激活的实现（SPI 的 MP 实现 + recorder）是注册表状态冲突，直接报错
            try {
                SearchUtil.applyConditions(new MPJLambdaWrapper<RouteEntity>(), RouteEntity.class,
                        Collections.singletonList(QueryCondition.of("name", "EQ", "张")));
                fail("多命中应该抛 IllegalStateException");
            }
            catch (IllegalStateException ignored) { }
        }
        finally {
            SearchUtil.unregisterQuerier(recorder.getClass());
        }
        // 注销冗余实现后恢复单命中，正常路由到 MyBatis-Plus 实现
        MPJLambdaWrapper<RouteEntity> wrapper = new MPJLambdaWrapper<>();
        assertTrue(SearchUtil.applyConditions(wrapper, RouteEntity.class,
                Collections.singletonList(QueryCondition.of("name", "EQ", "张"))));
        assertEquals("name = #{ew.paramNameValuePairs.MPGENVAL1}", conditions(wrapper));
    }

    @Test
    public void unregisterRemovesRegistrations() {
        RecordingSorter sorter = new RecordingSorter();
        SearchUtil.registerSorter(sorter);
        SearchUtil.unregisterSorter(sorter.getClass());
        for (Sorter registered : SearchUtil.getSorters()) {
            assertFalse("注销后不应再出现在实现列表", registered instanceof RecordingSorter);
        }
        RecordingQuerier querier = new RecordingQuerier();
        SearchUtil.registerQuerier(querier);
        SearchUtil.unregisterQuerier(querier.getClass());
        for (Querier registered : SearchUtil.getQueriers()) {
            assertFalse("注销后不应再出现在实现列表", registered instanceof RecordingQuerier);
        }
    }

    @Test
    public void getByClassCachedAndDeterministic() {
        Sorter firstSorter = SearchUtil.getSorter(MyBatisPlusFieldSorter.class);
        Sorter secondSorter = SearchUtil.getSorter(MyBatisPlusFieldSorter.class);
        // 按实现类获取是确定性的：同一实现类返回同一实例
        assertSame(firstSorter, secondSorter);
        assertTrue(firstSorter instanceof MyBatisPlusFieldSorter);
        Querier firstQuerier = SearchUtil.getQuerier(MyBatisPlusFieldQuerier.class);
        Querier secondQuerier = SearchUtil.getQuerier(MyBatisPlusFieldQuerier.class);
        assertSame(firstQuerier, secondQuerier);
        assertTrue(firstQuerier instanceof MyBatisPlusFieldQuerier);
    }

    // endregion


    private static String orderBySegment(MPJLambdaWrapper<?> wrapper) {
        String sql = wrapper.getExpression().getOrderBy().getSqlSegment();
        if (sql == null) { return ""; }
        // 渲染结果带 " ORDER BY " 前缀，归一化掉，只保留列与方向
        return sql.replace("ORDER BY", "").trim();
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


    // region ======== 测试用类型 ========

    @TableName("tb_route")
    public static class RouteEntity {
        @TableId
        private Long id;
        private String name;

        public Long getId() { return id; }
        public void setId(Long id) { this.id = id; }
        public String getName() { return name; }
        public void setName(String name) { this.name = name; }
    }

    /**
     * 录制型假实现：支持 MPJLambdaWrapper，但不做任何事，仅记录被调用.
     */
    private static class RecordingSorter implements Sorter {

        private boolean invoked;

        @Override
        public boolean supports(Object target) {

            return target instanceof MPJLambdaWrapper;
        }

        @Override
        public boolean applySort(Object target, Class<?> entityClass, List<SortField> sortFields, Map<String, Object> options) {
            invoked = true;
            return true;
        }
    }

    /**
     * 录制型假实现：支持 MPJLambdaWrapper，但不做任何事，仅记录被调用.
     */
    private static class RecordingQuerier implements Querier {

        private boolean invoked;

        @Override
        public boolean supports(Object target) {

            return target instanceof MPJLambdaWrapper;
        }

        @Override
        public boolean applyConditions(Object target, Class<?> entityClass, List<QueryCondition> conditions, Map<String, Object> options) {
            invoked = true;
            return true;
        }
    }

    // endregion

}
