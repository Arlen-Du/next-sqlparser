package com.arlenet.sqlparser.starrocks;

import org.antlr.v4.runtime.CharStream;
import org.antlr.v4.runtime.IntStream;
import org.antlr.v4.runtime.misc.Interval;

/**
 * 包装 ANTLR CharStream，使 StarRocks 词法分析器在匹配关键字时不区分大小写，
 * 同时保留 getText() 返回原始 SQL 文本。
 */
public class UpperCaseCharStream implements CharStream {
    private final CharStream wrapped;

    public UpperCaseCharStream(CharStream wrapped) {
        this.wrapped = wrapped;
    }

    @Override
    public void consume() {
        wrapped.consume();
    }

    @Override
    public String getSourceName() {
        return wrapped.getSourceName();
    }

    @Override
    public int index() {
        return wrapped.index();
    }

    @Override
    public int mark() {
        return wrapped.mark();
    }

    @Override
    public void release(int marker) {
        wrapped.release(marker);
    }

    @Override
    public void seek(int index) {
        wrapped.seek(index);
    }

    @Override
    public int size() {
        return wrapped.size();
    }

    @Override
    public String getText(Interval interval) {
        return wrapped.getText(interval);
    }

    @Override
    public int LA(int i) {
        int la = wrapped.LA(i);
        if (la == 0 || la == IntStream.EOF) {
            return la;
        }
        return Character.toUpperCase(la);
    }
}
