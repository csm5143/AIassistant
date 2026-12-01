package com.aiproject.aiassitant.module.documentqa.service;

import com.aiproject.aiassitant.module.chat.entity.ChatSession;
import com.aiproject.aiassitant.module.chat.mapper.ChatMessageMapper;
import com.aiproject.aiassitant.module.chat.mapper.ChatSessionMapper;
import com.aiproject.aiassitant.module.knowledge.service.EnhancedPdfParser;
import com.aiproject.aiassitant.module.knowledge.service.SourceDocumentParser;
import com.aiproject.aiassitant.security.AppPrincipal;
import dev.langchain4j.model.embedding.EmbeddingModel;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.font.PDType1Font;
import org.apache.pdfbox.pdmodel.font.Standard14Fonts;
import org.apache.pdfbox.pdmodel.graphics.image.LosslessFactory;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class PdfOverviewTest {
    @Test
    void overviewUsesPhysicalPagesAndSkipsEmbeddings() throws Exception {
        var embedding = mock(EmbeddingModel.class);
        var chatSessions = mock(ChatSessionMapper.class);
        var storedSessions = mock(DocumentQaSessionStore.class);
        var owner = new ChatSession();
        owner.setUserId("test-owner");
        when(chatSessions.selectById("chat")).thenReturn(owner);
        when(storedSessions.listIds("test-owner")).thenReturn(Set.of());
        var parser = new SourceDocumentParser();
        var service = new DocumentQaService(embedding, parser, chatSessions, mock(ChatMessageMapper.class), storedSessions);
        var checkpoint = new DocumentQaService.UploadCheckpoint() {
            @Override public boolean overview() { return true; }
        };
        var progress = new ArrayList<String>();
        byte[] pdf = fixture(40, true);
        SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(
                new AppPrincipal("test-owner", "fixture", "user", List.of("USER")), null, List.of()));
        try {
            var result = service.upload(new MockMultipartFile("file", "sample.pdf", "application/pdf", pdf),
                    "chat", event -> progress.add(event.phase()), checkpoint);
            var session = service.getSessionOrThrow("chat");
            assertEquals(true, result.get("overview"));
            assertEquals(40, session.source.parseReport().totalPages());
            assertEquals(List.of(1, 8, 16, 24, 32, 40), session.locations.stream().map(SourceDocumentParser.LocatedChunk::page).toList());
            assertTrue(session.chunks.get(5).contains("section 40"));
            assertFalse(progress.contains("EMBEDDING"));
            assertEquals(1, service.sourceView("chat", 1, session.sourceVersion).page());
            verifyNoInteractions(embedding);

            when(storedSessions.load("chat")).thenReturn(new DocumentQaSessionStore.StoredSession(
                    "chat", "test-owner", "sample.pdf", List.of(), session.createdAt, session.lastAccess(),
                    session.source, session.locations, session.sourceVersion));
            var restarted = new DocumentQaService(embedding, parser, chatSessions, mock(ChatMessageMapper.class), storedSessions);
            assertEquals(session.chunks, restarted.getSessionOrThrow("chat").chunks);
        } finally {
            SecurityContextHolder.clearContext();
        }
    }

    @Test
    void scanOverviewUsesLocalRecognitionOnlyOnSelectedPages() throws Exception {
        var enhanced = mock(EnhancedPdfParser.class);
        when(enhanced.enhance(any(), anyMap(), eq(true), any())).thenAnswer(invocation -> {
            java.util.Map<Integer, Boolean> pages = invocation.getArgument(1);
            assertEquals(List.of(1, 7, 13, 20, 26, 33), new ArrayList<>(pages.keySet()));
            assertTrue(pages.values().stream().allMatch(Boolean::booleanValue));
            var segments = pages.keySet().stream().map(page -> new EnhancedPdfParser.Segment(page, "text", "Example scanned text on page " + page)).toList();
            var report = new SourceDocumentParser.ParseReport("test", 33, 0, 6, 6, 0, 0, 0, 0, 0, 0, List.of());
            return new EnhancedPdfParser.Result(segments, report);
        });
        var source = new SourceDocumentParser(enhanced).parsePdfOverview(fixture(33, false), new SourceDocumentParser.ProgressListener() {});
        assertEquals(33, source.parseReport().totalPages());
        assertEquals(6, source.blocks().size());
        assertEquals(6, source.parseReport().ocrPages());
        verify(enhanced, times(1)).enhance(any(), anyMap(), eq(true), any());
    }

    @Test
    void textReadingCoversEveryPageAndKeepsThePageForFollowups() throws Exception {
        var enhanced = mock(EnhancedPdfParser.class);
        var parser = new SourceDocumentParser(enhanced);
        var source = parser.readPdfText(fixture(40, true), null, null, false, new SourceDocumentParser.ProgressListener() {});
        assertEquals(40, source.blocks().size());
        assertTrue(source.pdfReading().unreadPages().isEmpty());
        verifyNoInteractions(enhanced);
        var chunks = parser.chunks(source, 500, 100);
        var session = new DocumentQaService.DocSession("chat", "owner", "fixture.pdf",
                chunks.stream().map(SourceDocumentParser.LocatedChunk::content).toList(),
                List.of(), 1, 1, source, chunks, "version");
        assertEquals(40, PdfReadingEvidence.select(session, "这份文件大概是什么内容").size());
        assertEquals(List.of(9), PdfReadingEvidence.requestedPages("第九页的说明"));
        assertEquals(List.of(9, 10, 11), PdfReadingEvidence.requestedPages("第九至十一页"));
        assertEquals(9, PdfReadingEvidence.select(session, "第9页讲什么").get(0).chunkIndex());
        session.history.add(dev.langchain4j.data.message.UserMessage.from("第九页为什么选 B？"));
        session.history.add(dev.langchain4j.data.message.UserMessage.from("那 A 呢？"));
        assertEquals(9, PdfReadingEvidence.select(session, "选项 C 呢？").get(0).chunkIndex());
        assertEquals(17, PdfReadingEvidence.select(session, "第17页呢？").get(0).chunkIndex());
        assertEquals(23, PdfReadingEvidence.select(session, "那第五题为什么选 A？").get(0).chunkIndex());
    }

    @Test
    void supplementAndLayoutKeepOtherPagesAndOnlyProcessTheRequestedPage() throws Exception {
        var enhanced = mock(EnhancedPdfParser.class);
        var processed = new ArrayList<List<Integer>>();
        var modes = new ArrayList<Boolean>();
        when(enhanced.enhance(any(), anyMap(), anyBoolean(), any(), eq(false))).thenAnswer(invocation -> {
            java.util.Map<Integer, Boolean> pages = invocation.getArgument(1);
            processed.add(List.copyOf(pages.keySet()));
            modes.add(invocation.getArgument(2));
            var segments = pages.keySet().stream().map(page -> new EnhancedPdfParser.Segment(page, "text",
                    "OCR text from page " + page)).toList();
            var report = new SourceDocumentParser.ParseReport("test", 10, 0, pages.size(), pages.size(),
                    0, 0, 0, 0, 0, 0, List.of());
            return new EnhancedPdfParser.Result(segments, report);
        });
        var parser = new SourceDocumentParser(enhanced);
        var listener = new SourceDocumentParser.ProgressListener() {};
        byte[] scanned = mixedFixture();
        var first = parser.readPdfText(scanned, null, null, false, listener);
        assertTrue(first.pdfReading().unreadPages().contains(7));
        assertEquals(7, first.blocks().size());
        var followed = parser.readPdfText(scanned, first, 7, false, listener);
        assertFalse(followed.pdfReading().unreadPages().contains(7));
        assertEquals(8, followed.blocks().size());
        assertTrue(followed.text().contains("OCR text from page 7"));
        assertTrue(followed.text().contains("Native cover"));
        var layout = parser.readPdfText(scanned, followed, 7, true, listener);
        assertEquals(List.of(7), layout.pdfReading().layoutPages());
        parser.readPdfText(scanned, layout, 7, true, listener);
        assertEquals(List.of(List.of(2, 3, 5, 6, 8, 10), List.of(7), List.of(7)), processed);
        assertEquals(List.of(true, true, false), modes);
    }

    private byte[] mixedFixture() throws IOException {
        try (var document = new PDDocument(); var output = new ByteArrayOutputStream()) {
            var font = new PDType1Font(Standard14Fonts.FontName.HELVETICA);
            var bitmap = new java.awt.image.BufferedImage(240, 360, java.awt.image.BufferedImage.TYPE_INT_RGB);
            var image = LosslessFactory.createFromImage(document, bitmap);
            for (int index = 1; index <= 10; index++) {
                var page = new PDPage();
                document.addPage(page);
                try (var stream = new PDPageContentStream(document, page)) {
                    if (index == 1) {
                        stream.beginText(); stream.setFont(font, 12); stream.newLineAtOffset(48, 700);
                        stream.showText("Native cover"); stream.endText();
                    } else stream.drawImage(image, 20, 20, 570, 750);
                }
            }
            document.save(output);
            return output.toByteArray();
        }
    }

    private byte[] fixture(int pages, boolean includeText) throws IOException {
        try (var document = new PDDocument(); var output = new ByteArrayOutputStream()) {
            var font = new PDType1Font(Standard14Fonts.FontName.HELVETICA);
            for (int index = 1; index <= pages; index++) {
                var page = new PDPage();
                document.addPage(page);
                if (!includeText) continue;
                try (var stream = new PDPageContentStream(document, page)) {
                    stream.beginText();
                    stream.setFont(font, 12);
                    stream.newLineAtOffset(48, 700);
                    stream.showText((index == 23 ? "5. " : "") + "This fixture explains the document topic, section " + index + ".");
                    stream.endText();
                }
            }
            document.save(output);
            return output.toByteArray();
        }
    }
}
