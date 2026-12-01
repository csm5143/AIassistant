package com.aiproject.aiassitant.module.knowledge.service;
import com.aiproject.aiassitant.module.knowledge.entity.KbDocument;
import com.aiproject.aiassitant.module.knowledge.mapper.KbDocumentMapper;
import com.aiproject.aiassitant.security.AppPrincipal;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import java.nio.file.*;import java.nio.charset.StandardCharsets;import java.util.List;
import static org.mockito.Mockito.*;
import static org.junit.jupiter.api.Assertions.*;
class DocumentExportSnapshotTest {
    @TempDir Path dir;
    final KbDocumentMapper docs=mock(KbDocumentMapper.class);final DocumentParser parser=mock(DocumentParser.class);
    final SourceSnapshotService snapshots=mock(SourceSnapshotService.class);final KnowledgeStorageService storage=mock(KnowledgeStorageService.class);
    final DocumentExportService service=new DocumentExportService(docs,parser,snapshots,storage);
    @BeforeEach void setup(){SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(new AppPrincipal("u","u","user",List.of("USER")),"test",List.of()));var d=new KbDocument();d.setId("version1");d.setUserId("u");d.setFilename("form.docx");when(docs.selectById("version1")).thenReturn(d);}
    @AfterEach void cleanup(){SecurityContextHolder.clearContext();}
    @Test void exportUsesWholeImmutableOcrSnapshotWithoutReparsingOriginal()throws Exception{
        String text="图中恢复的字段\n职位代码001234\n"+"完整原文".repeat(30000)+"END-OF-SNAPSHOT";
        when(snapshots.load("version1")).thenReturn(new SourceDocumentParser.SourceDocument(text,List.of()));
        String exported=new String(service.exportDocument("version1","md").data(),StandardCharsets.UTF_8);
        assertTrue(exported.contains(text));verifyNoInteractions(storage,parser);
    }
    @Test void legacyExportResolvesConfiguredStorageInsteadOfHardCodedRelativeUploads()throws Exception{
        var d=docs.selectById("version1");d.setFilename("legacy.txt");var file=dir.resolve("original.txt");Files.writeString(file,"原始旧文档内容");when(storage.previewFile(d)).thenReturn(file);
        assertTrue(new String(service.exportDocument("version1","md").data(),StandardCharsets.UTF_8).contains("原始旧文档内容"));
    }
    @Test void anotherOwnerCannotReadTheSnapshotThroughExport(){docs.selectById("version1").setUserId("other");assertThrows(Exception.class,()->service.exportDocument("version1","md"));verifyNoInteractions(snapshots,storage,parser);}
    @Test void pdfExportPreservesFencedCodeInsteadOfReplacingItsBody()throws Exception{
        when(snapshots.load("version1")).thenReturn(new SourceDocumentParser.SourceDocument("正文\n\n```text\nUNIQUE-CODE-LINE-731\n```",List.of()));
        try(var pdf=org.apache.pdfbox.Loader.loadPDF(service.exportDocument("version1","pdf").data())){
            assertTrue(new org.apache.pdfbox.text.PDFTextStripper().getText(pdf).contains("UNIQUE-CODE-LINE-731"));
        }
    }
}
