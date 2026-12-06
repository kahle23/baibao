package baibao.data.search;

import kunlun.data.search.model.MatchType;
import org.junit.Test;

import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;

/**
 * MatchType 宽松解析的纯内存测试.
 * 覆盖：枚举名直传、大小写/空白/分隔符归一化、常用别名（业务口径）、空白与未知返回 null.
 * @author Kahle
 */
public class MatchTypeTest {


    @Test
    public void enumNameResolved() {
        for (MatchType type : MatchType.values()) {
            assertSame(type, MatchType.of(type.name()));
        }
    }

    @Test
    public void normalizationApplied() {
        // 忽略大小写、首尾空白、下划线/横线/空格分隔
        assertSame(MatchType.EQ, MatchType.of(" eq "));
        assertSame(MatchType.EQ, MatchType.of("Eq"));
        assertSame(MatchType.NOT_LIKE, MatchType.of("not_like"));
        assertSame(MatchType.NOT_LIKE, MatchType.of("NotLike"));
        assertSame(MatchType.NOT_LIKE, MatchType.of("NOT-LIKE"));
        assertSame(MatchType.LIKE_START, MatchType.of("like start"));
        assertSame(MatchType.NOT_NULL, MatchType.of(" not_null "));
    }

    @Test
    public void aliasesResolved() {
        // 常用别名（含业务口径的 range = BETWEEN）
        assertSame(MatchType.EQ, MatchType.of("equals"));
        assertSame(MatchType.EQ, MatchType.of("equal"));
        assertSame(MatchType.NE, MatchType.of("neq"));
        assertSame(MatchType.NE, MatchType.of("NEQ"));
        assertSame(MatchType.NE, MatchType.of("notequals"));
        assertSame(MatchType.BETWEEN, MatchType.of("range"));
        assertSame(MatchType.BETWEEN, MatchType.of("RANGE"));
        assertSame(MatchType.LIKE_START, MatchType.of("startsWith"));
        assertSame(MatchType.LIKE_START, MatchType.of("startwith"));
        assertSame(MatchType.LIKE_START, MatchType.of("prefix"));
        assertSame(MatchType.LIKE_END, MatchType.of("endsWith"));
        assertSame(MatchType.LIKE_END, MatchType.of("suffix"));
        assertSame(MatchType.IS_NULL, MatchType.of("null"));
        assertSame(MatchType.NOT_NULL, MatchType.of("notnull"));
    }

    @Test
    public void notEmptyResolved() {
        // 无值型新增档位：枚举名随归一化注册自动可解析（名称形态忽略大小写与分隔符）
        assertSame(MatchType.NOT_EMPTY, MatchType.of("notEmpty"));
        assertSame(MatchType.NOT_EMPTY, MatchType.of("NOT_EMPTY"));
        assertSame(MatchType.NOT_EMPTY, MatchType.of("not_empty"));
        assertSame(MatchType.NOT_EMPTY, MatchType.of(" not-empty "));
    }

    @Test
    public void blankAndUnknownReturnNull() {
        // 空白与未识别返回 null（由调用方决定跳过或告警），不抛异常
        assertNull(MatchType.of(null));
        assertNull(MatchType.of(""));
        assertNull(MatchType.of("   "));
        assertNull(MatchType.of("garbage"));
        assertNull(MatchType.of("between!"));
    }

    @Test
    public void aliasTableCoversAllEnumNames() {
        // 自检：每个枚举的归一化名都能被解析（别名表注册完整性）
        for (MatchType type : MatchType.values()) {
            String normalized = type.name().trim().toLowerCase()
                    .replace("_", "").replace("-", "").replace(" ", "");
            assertSame(type, MatchType.of(normalized));
        }
    }

}
