package org.vtrade.llm.flink;

import org.apache.flink.api.common.eventtime.WatermarkStrategy;
import org.apache.flink.api.common.serialization.SimpleStringSchema;
import org.apache.flink.connector.kafka.source.KafkaSource;
import org.apache.flink.connector.kafka.source.enumerator.initializer.OffsetsInitializer;
import org.apache.flink.streaming.api.datastream.DataStream;
import org.apache.flink.streaming.api.environment.StreamExecutionEnvironment;

public class FlinkKafkaConsumerDemo {
    public static void main(String[] args) throws Exception {
        StreamExecutionEnvironment env = StreamExecutionEnvironment.getExecutionEnvironment();
        env.setParallelism(1);

        // 开启Checkpoint，每隔5s做一次状态快照，故障自动恢复offset
        env.enableCheckpointing(5000);

        // 构建Kafka Source，消费 fund_entity_sync_msg
        KafkaSource<String> kafkaSource = KafkaSource.<String>builder()
                .setBootstrapServers("10.80.2.245:9092") // 你的kafka地址
                .setTopics("fund_entity_sync_msg")
                .setGroupId("flink-fund-entity-group")
                .setStartingOffsets(OffsetsInitializer.earliest()) // 启动从最新消息读；earliest从头读
                .setValueOnlyDeserializer(new SimpleStringSchema()) // 消息value当做字符串
                .build();

        // 读取Kafka流
        DataStream<String> kafkaStream = env.fromSource(kafkaSource, WatermarkStrategy.noWatermarks(), "kafka-source");

        // 业务处理：简单转换，过滤空消息
        DataStream<String> processedStream = kafkaStream
                .filter(msg -> msg != null && !msg.trim().isEmpty())
                .map(msg -> "【处理后】" + msg);

        processedStream.print();

        env.execute("flink-consume-fund-entity-sync");
    }
}
