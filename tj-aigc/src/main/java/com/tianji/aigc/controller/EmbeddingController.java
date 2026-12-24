package com.tianji.aigc.controller;

import cn.hutool.core.collection.CollStreamUtil;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.ai.document.Document;
import org.springframework.ai.embedding.EmbeddingModel;
import org.springframework.ai.embedding.EmbeddingResponse;
import org.springframework.ai.vectorstore.SearchRequest;
import org.springframework.ai.vectorstore.VectorStore;
import org.springframework.web.bind.annotation.*;

import java.util.Collections;
import java.util.List;

@Slf4j
@RestController
@RequestMapping("/embedding")
@RequiredArgsConstructor
public class EmbeddingController {

    // 向量数据库
    private final VectorStore vectorStore;
    // 嵌入模型
    private final EmbeddingModel embeddingModel;


    @PostMapping
    public void saveVectorStore(@RequestParam("messages") List<String> messages) {
        log.info("保存到向量数据库中，消息数据：{}", messages);
        //构建文档
        List<Document> documents = CollStreamUtil.toList(messages, message -> Document.builder()
                .text(message)
                .build());
        //存储到向量数据库中
        this.vectorStore.add(documents);
        log.info("保存到向量数据库成功, 数量：{}", messages.size());
    }

    /**
     * 保存文本到向量库
     */
    @GetMapping
    public EmbeddingResponse embedding(@RequestParam("message") String message) {
        return embeddingModel.embedForResponse(List.of(message));
    }

    /**
     * 删除向量数据库
     */
    @DeleteMapping
    public void deleteVectorStore(@RequestParam("ids") List<String> ids) {
        log.info("清空向量数据库中，ids：{}", ids);
        vectorStore.delete(ids);
        log.info("清空向量数据库成功");
    }

    /**
     * 搜索单个
     */
    @GetMapping("/search")
    public List<Document> search(@RequestParam("message") String query) {
        return vectorStore.similaritySearch(
                SearchRequest.builder()
                        .query(query) // 查询内容
                        .topK(5) // 返回Top 5个结果
                        .build());
    }


    /**
     * 搜索全部
     */
    //@GetMapping("/search/all")
    //public List<Document> searchAll() {
    //    return vectorStore.similaritySearch(
    //            SearchRequest.builder()
    //                    .query("") // 查询内容
    //                    .topK(999) // 返回Top 999个结果
    //                    .build());
    //}

}