package com.localmind.bootstrap.seed;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.localmind.ai.kb.entity.KbDocument;
import com.localmind.ai.kb.mapper.KbDocumentMapper;
import com.localmind.ai.kb.pipeline.DocumentPipeline;
import com.localmind.ai.kb.service.DocumentResponse;
import com.localmind.ai.kb.service.KbDocumentService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Component;
import org.springframework.web.multipart.MultipartFile;

import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.List;

/**
 * 把内置知识库语料幂等导入并同步建索引（v1.3.0 T5）。
 *
 * <p>约定：
 * <ul>
 *   <li>按 {@code (shopId, title)} 判重：不存在则用 {@link KbDocumentService#upload} 落盘入库，
 *       再把文档同步交给 {@link DocumentPipeline#process(Long)} 解析、切块、向量化并写入索引；</li>
 *   <li>已存在则直接对原 document 再次 {@code process}，用于重启后重建 memory 向量索引；</li>
 *   <li>每篇单独 try/catch：单篇失败只记日志，不影响同批其它文档，也不拖垮应用启动；</li>
 *   <li>平台通用文档的 {@code shopId} 固定为 {@link KbDocumentService#UNBOUND_SHOP_ID}（0）。</li>
 * </ul>
 */
@Component
public class DemoKbSeeder {

    private static final Logger log = LoggerFactory.getLogger(DemoKbSeeder.class);

    private final KbDocumentService documentService;
    private final DocumentPipeline documentPipeline;
    private final KbDocumentMapper documentMapper;

    public DemoKbSeeder(KbDocumentService documentService, DocumentPipeline documentPipeline,
                        KbDocumentMapper documentMapper) {
        this.documentService = documentService;
        this.documentPipeline = documentPipeline;
        this.documentMapper = documentMapper;
    }

    /**
     * 顺序处理一批文档，返回成功进入 READY 的数量。
     *
     * @param shopId  店铺 ID；平台通用文档传 0
     * @param ownerId 文档归属用户（商家账号）
     * @param docs    文档清单
     * @return 处理成功的文档数
     */
    public int seedDocuments(long shopId, long ownerId, List<DemoDataCatalog.DocSeed> docs) {
        int ready = 0;
        for (DemoDataCatalog.DocSeed doc : docs) {
            try {
                if (processOne(shopId, ownerId, doc)) {
                    ready++;
                }
            } catch (Exception exception) {
                log.error("知识库文档种子处理失败：shopId={}, title={}, resource={}, error={}",
                        shopId, doc.title(), doc.resource(), exception.toString());
            }
        }
        return ready;
    }

    /** 平台通用文档：shopId=0；返回成功进入 READY 的数量。 */
    public int seedPlatformDocuments(long ownerId, List<DemoDataCatalog.PlatformDocSeed> docs) {
        int ready = 0;
        for (DemoDataCatalog.PlatformDocSeed doc : docs) {
            try {
                if (processOne(KbDocumentService.UNBOUND_SHOP_ID, ownerId,
                        new DemoDataCatalog.DocSeed(doc.resource(), doc.title(), doc.docType()))) {
                    ready++;
                }
            } catch (Exception exception) {
                log.error("平台通用知识库文档种子处理失败：title={}, resource={}, error={}",
                        doc.title(), doc.resource(), exception.toString());
            }
        }
        return ready;
    }

    private boolean processOne(long shopId, long ownerId, DemoDataCatalog.DocSeed doc) throws IOException {
        KbDocument existing = documentMapper.selectOne(new LambdaQueryWrapper<KbDocument>()
                .eq(KbDocument::getShopId, shopId)
                .eq(KbDocument::getTitle, doc.title())
                .last("LIMIT 1"));
        long documentId;
        if (existing == null) {
            byte[] content = readResource(doc.resource());
            MultipartFile file = new InMemoryMultipartFile(doc.title() + ".md", "text/markdown", content);
            DocumentResponse response = documentService.upload(ownerId, shopId, file, doc.title(), doc.docType());
            documentId = response.id();
            log.info("已导入内置知识库文档：id={}, shopId={}, title={}", documentId, shopId, doc.title());
        } else {
            documentId = existing.getId();
        }
        documentPipeline.process(documentId);
        KbDocument after = documentMapper.selectById(documentId);
        boolean ready = after != null && DocumentPipeline.STATUS_READY.equals(after.getStatus())
                && after.getChunkCount() != null && after.getChunkCount() > 0;
        if (!ready) {
            log.warn("内置知识库文档未进入 READY：id={}, title={}, status={}, error={}",
                    documentId, doc.title(), after == null ? "null" : after.getStatus(),
                    after == null ? "null" : after.getErrorMsg());
        }
        return ready;
    }

    static byte[] readResource(String resource) throws IOException {
        ClassPathResource classPathResource = new ClassPathResource(resource);
        if (!classPathResource.exists()) {
            throw new IOException("内置资源不存在：" + resource);
        }
        try (InputStream in = classPathResource.getInputStream()) {
            return in.readAllBytes();
        }
    }

    /** 内存中的 Markdown MultipartFile，避免为一次性种子落临时文件。 */
    static final class InMemoryMultipartFile implements MultipartFile {

        private final String filename;
        private final String contentType;
        private final byte[] content;

        InMemoryMultipartFile(String filename, String contentType, byte[] content) {
            this.filename = filename;
            this.contentType = contentType;
            this.content = content;
        }

        @Override
        public String getName() {
            return "file";
        }

        @Override
        public String getOriginalFilename() {
            return filename;
        }

        @Override
        public String getContentType() {
            return contentType;
        }

        @Override
        public boolean isEmpty() {
            return content == null || content.length == 0;
        }

        @Override
        public long getSize() {
            return content == null ? 0L : content.length;
        }

        @Override
        public byte[] getBytes() {
            return content == null ? new byte[0] : content.clone();
        }

        @Override
        public InputStream getInputStream() {
            return new ByteArrayInputStream(getBytes());
        }

        @Override
        public void transferTo(File dest) throws IOException, IllegalStateException {
            transferTo(dest.toPath());
        }

        @Override
        public void transferTo(Path dest) throws IOException, IllegalStateException {
            Files.copy(getInputStream(), dest, StandardCopyOption.REPLACE_EXISTING);
        }
    }
}
