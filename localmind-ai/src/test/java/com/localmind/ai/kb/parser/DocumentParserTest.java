package com.localmind.ai.kb.parser;

import com.localmind.common.exception.BizException;
import com.localmind.common.exception.ErrorCode;
import org.apache.tika.Tika;
import org.apache.tika.exception.TikaException;
import org.apache.tika.metadata.Metadata;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockMultipartFile;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class DocumentParserTest {

    private final DocumentParser parser = new DocumentParser();

    @Test
    void parseTxtShouldReadUtf8AndTrim() {
        MockMultipartFile file = new MockMultipartFile("file", "faq.txt", "text/plain",
                "\n\n  七天无理由退款  \n\n".getBytes(StandardCharsets.UTF_8));

        assertThat(parser.parse(file)).isEqualTo("七天无理由退款");
    }

    @Test
    void parseMarkdownShouldKeepOriginalMarkdownStructure() {
        String markdown = "# 退款政策\n\n- 七天无理由\n- 运费险\n";
        MockMultipartFile file = new MockMultipartFile("file", "policy.md", "text/markdown",
                markdown.getBytes(StandardCharsets.UTF_8));

        assertThat(parser.parse(file)).isEqualTo("# 退款政策\n\n- 七天无理由\n- 运费险");
    }

    @Test
    void parseTxtShouldNotDelegateToTika() {
        Tika tika = mock(Tika.class);
        DocumentParser textParser = new DocumentParser(tika);
        MockMultipartFile file = new MockMultipartFile("file", "a.txt", "text/plain",
                "纯文本".getBytes(StandardCharsets.UTF_8));

        assertThat(textParser.parse(file)).isEqualTo("纯文本");
        verifyNoInteractions(tika);
    }

    @Test
    void parseShouldStripBomAndUnifyNewlines() {
        String raw = "\uFEFF第一段\r\n\r\n\r\n\r\n第二段\r结束";
        MockMultipartFile file = new MockMultipartFile("file", "a.txt", "text/plain",
                raw.getBytes(StandardCharsets.UTF_8));

        assertThat(parser.parse(file)).isEqualTo("第一段\n\n第二段\n结束");
    }

    @Test
    void parseShouldRejectUnsupportedExtension() {
        MockMultipartFile file = new MockMultipartFile("file", "a.exe", "application/octet-stream",
                new byte[]{1, 2, 3});

        assertThatThrownBy(() -> parser.parse(file))
                .isInstanceOfSatisfying(BizException.class, exception -> {
                    assertThat(exception.getErrorCode()).isEqualTo(ErrorCode.PARAM_INVALID);
                    assertThat(exception.getMessage())
                            .contains("文档解析失败")
                            .contains("不支持的文件类型");
                });
    }

    @Test
    void parseShouldRejectEmptyMultipartFile() {
        MockMultipartFile file = new MockMultipartFile("file", "a.txt", "text/plain", new byte[0]);

        assertThatThrownBy(() -> parser.parse(file))
                .isInstanceOf(BizException.class)
                .hasMessageContaining("文件不能为空");
    }

    @Test
    void parseShouldRejectBlankText() {
        MockMultipartFile file = new MockMultipartFile("file", "a.txt", "text/plain",
                " \n\n\t ".getBytes(StandardCharsets.UTF_8));

        assertThatThrownBy(() -> parser.parse(file))
                .isInstanceOf(BizException.class)
                .hasMessageContaining("未提取到有效文本");
    }

    @Test
    void parseShouldRejectMissingFilename() {
        assertThatThrownBy(() -> parser.parse(new ByteArrayInputStream(new byte[]{1}), null))
                .isInstanceOf(BizException.class)
                .hasMessageContaining("文件名不能为空");
    }

    @Test
    void parseShouldWrapTikaExceptionAsInternalError() throws Exception {
        Tika tika = mock(Tika.class);
        DocumentParser brokenParser = new DocumentParser(tika);
        when(tika.parseToString(any(InputStream.class), any(Metadata.class)))
                .thenThrow(new TikaException("boom"));

        assertThatThrownBy(() -> brokenParser.parse(new ByteArrayInputStream(new byte[]{1}), "a.pdf"))
                .isInstanceOfSatisfying(BizException.class, exception -> {
                    assertThat(exception.getErrorCode()).isEqualTo(ErrorCode.INTERNAL);
                    assertThat(exception.getMessage()).contains("文档解析失败：boom");
                });
    }

    @Test
    void parseShouldWrapTikaIoExceptionAsInternalError() throws Exception {
        Tika tika = mock(Tika.class);
        DocumentParser brokenParser = new DocumentParser(tika);
        when(tika.parseToString(any(InputStream.class), any(Metadata.class)))
                .thenThrow(new IOException("io boom"));

        assertThatThrownBy(() -> brokenParser.parse(new ByteArrayInputStream(new byte[]{1}), "a.docx"))
                .isInstanceOfSatisfying(BizException.class, exception -> {
                    assertThat(exception.getErrorCode()).isEqualTo(ErrorCode.INTERNAL);
                    assertThat(exception.getMessage()).contains("文档解析失败：io boom");
                });
    }

    @Test
    void cleanShouldCollapseThreeOrMoreBlankLinesAndKeepParagraphGap() {
        String cleaned = DocumentParser.clean("\uFEFFa\r\n\r\n\r\n\r\nb\r\n\r\nc  ");

        assertThat(cleaned).isEqualTo("a\n\nb\n\nc");
    }

    @Test
    void parsePdfShouldUseTikaResult() throws Exception {
        Tika tika = mock(Tika.class);
        DocumentParser pdfParser = new DocumentParser(tika);
        when(tika.parseToString(any(InputStream.class), any(Metadata.class)))
                .thenReturn("PDF 正文\r\n\r\n\r\n第二段");

        assertThat(pdfParser.parse(new ByteArrayInputStream(new byte[]{1}), "manual.pdf"))
                .isEqualTo("PDF 正文\n\n第二段");
    }
}
