package io.nop.stream.flow.builder.functions;

import io.nop.api.core.convert.ConvertHelper;
import io.nop.core.lang.eval.IEvalFunction;
import io.nop.stream.core.common.eventtime.TimestampAssigner;
import io.nop.stream.core.common.eventtime.TimestampAssignerSupplier;
import io.nop.stream.core.common.eventtime.WatermarkGeneratorSupplier;
import io.nop.stream.core.common.eventtime.WatermarkGenerator;
import io.nop.stream.core.common.eventtime.WatermarkOutput;
import io.nop.stream.core.common.eventtime.WatermarkStrategy;

/**
 * XPL-backed {@link WatermarkStrategy}: the DSL {@code <timestampsAndWatermarks>}
 * declaration's compiled {@code <timestampAssigner>} / {@code <watermarkGenerator>}
 * bodies (xdef-fn decode), shared by the legacy builder path and the IR launch path
 * (graph-ir WI9: the launcher binds the compiled strategy under the node id).
 *
 * <p>Missing bodies fall back to NoOp forms (item 11 FL-3): a missing assigner keeps
 * the record timestamp; a missing generator emits nothing — never an NPE downstream.
 */
public final class XplWatermarkStrategy<T> implements WatermarkStrategy<T> {

    private static final long serialVersionUID = 1L;

    private final IEvalFunction timestampAssignerBody;
    private final IEvalFunction watermarkGeneratorBody;

    public XplWatermarkStrategy(IEvalFunction timestampAssignerBody,
                                IEvalFunction watermarkGeneratorBody) {
        this.timestampAssignerBody = timestampAssignerBody;
        this.watermarkGeneratorBody = watermarkGeneratorBody;
    }

    @Override
    public TimestampAssigner<T> createTimestampAssigner(TimestampAssignerSupplier.Context context) {
        if (timestampAssignerBody == null) {
            return new NoOpTimestampAssigner<>();
        }
        return (event, recordTimestamp) -> ConvertHelper.toLong(
                timestampAssignerBody.call2(null, event, recordTimestamp,
                        XplFunctionSupport.newCallScope()));
    }

    @Override
    public WatermarkGenerator<T> createWatermarkGenerator(WatermarkGeneratorSupplier.Context context) {
        if (watermarkGeneratorBody == null) {
            return new NoOpWatermarkGenerator<>();
        }
        return new XplWatermarkGenerator<>(watermarkGeneratorBody);
    }

    private static final class NoOpWatermarkGenerator<T> implements WatermarkGenerator<T> {
        @Override
        public void onEvent(T event, long eventTimestamp, WatermarkOutput output) {
        }

        @Override
        public void onPeriodicEmit(WatermarkOutput output) {
        }
    }

    private static final class NoOpTimestampAssigner<T> implements TimestampAssigner<T> {
        @Override
        public long extractTimestamp(T element, long recordTimestamp) {
            return recordTimestamp;
        }
    }

    private static final class XplWatermarkGenerator<T> implements WatermarkGenerator<T> {

        private final IEvalFunction body;

        XplWatermarkGenerator(IEvalFunction body) {
            this.body = body;
        }

        @Override
        public void onEvent(T event, long eventTimestamp, WatermarkOutput output) {
            body.call3(null, event, eventTimestamp, output,
                    XplFunctionSupport.newCallScope());
        }

        @Override
        public void onPeriodicEmit(WatermarkOutput output) {
        }
    }
}
