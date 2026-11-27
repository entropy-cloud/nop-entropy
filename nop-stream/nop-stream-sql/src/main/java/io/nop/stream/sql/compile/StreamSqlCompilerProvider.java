package io.nop.stream.sql.compile;

import io.nop.stream.flow.spi.ISqlStreamCompiler;

import java.util.Map;

public class StreamSqlCompilerProvider implements ISqlStreamCompiler {

    private static final long serialVersionUID = 1L;

    // WI9: node forms are the primary SPI surface — the compiler product XNode
    // feeds the expansion paths directly (no XML-text round trip)
    @Override
    public io.nop.core.lang.xml.XNode compileSqlNode(String sql, Map<String, String> schema,
                                                     String sinkBean,
                                                     io.nop.stream.core.windowing.StreamEmitMode emit,
                                                     Map<String, Long> fieldLateness) {
        return StreamSqlCompiler.compileNode(null, sql, schema, sinkBean, emit, fieldLateness);
    }

    @Override
    public io.nop.core.lang.xml.XNode compileTransformNode(String sql, Map<String, String> schema,
                                                           io.nop.stream.core.windowing.StreamEmitMode emit,
                                                           Map<String, Long> fieldLateness) {
        return StreamSqlCompiler.compileTransformNode(null, sql, schema, emit, fieldLateness);
    }
}
