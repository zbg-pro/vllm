package org.vtrade.llm.flink;

import org.apache.flink.streaming.api.datastream.DataStream;
import org.apache.flink.streaming.api.environment.StreamExecutionEnvironment;

public class SimpleFlinkDemo {
    public static void main(String[] args) throws Exception {
        // 1. 获取流执行环境
        StreamExecutionEnvironment env = StreamExecutionEnvironment.getExecutionEnvironment();

        // 本地并行度，开发调试设1
        env.setParallelism(1);

        // 2. Source：读取socket流，本地先启动 nc -lk 9999
        DataStream<String> stream = env.socketTextStream("127.0.0.1", 9999);

        // 3. Transform 转换算子
        DataStream<String> resultStream = stream
                .filter(str -> str != null && !str.trim().isEmpty()) // 过滤空字符串
                .map(String::toUpperCase); // 转大写

        // 4. Sink：输出到控制台
        resultStream.print();

        // 5. 启动任务！Flink是懒加载，这行才真正执行
        env.execute("simple-flink-demo");
    }
}
