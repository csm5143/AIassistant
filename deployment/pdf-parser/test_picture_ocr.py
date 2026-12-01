import unittest
from text_cleanup import missing_picture_text_pages, merge_picture_ocr


class PictureOcrTest(unittest.TestCase):
    def test_sparse_picture_page_is_recovered_but_tables_and_rich_text_are_preserved(self):
        blocks = [dict(page=1, kind="text", text="教材水印"),
                  dict(page=2, kind="table", text="| 条款 | 金额 |"),
                  dict(page=3, kind="text", text="完整正文" * 100)]
        pictures = [dict(page=p) for p in [1, 2, 3, 99]]
        self.assertEqual([0], missing_picture_text_pages(blocks, pictures, 3))
        recovered = [dict(page=1, kind="text", text="考题分析与识记挖空题。" * 20)]
        result, warnings = merge_picture_ocr(blocks, recovered, [0])
        self.assertIn("考题分析", result[0]["text"])
        self.assertIn("层级和连线关系请核对", result[0]["text"])
        self.assertEqual(blocks[1:], result[1:])
        self.assertEqual(1, warnings[0]["page"])

    def test_empty_or_short_recovery_does_not_erase_existing_text(self):
        blocks = [dict(page=2, kind="text", text="已有的可靠文字")]
        result, warnings = merge_picture_ocr(blocks, [], [1])
        self.assertEqual(blocks, result)
        self.assertIn("不能视为完整识别", warnings[0]["message"])

    def test_selected_page_indices_keep_original_page_numbers(self):
        blocks = [dict(page=1, kind="text", text="完整内容" * 100),
                  dict(page=5, kind="text", text="水印")]
        recovered = [dict(page=5, kind="text", text="原始第五页的识别文字" * 20)]
        result, warnings = merge_picture_ocr(blocks, recovered, [4])
        self.assertEqual([1, 5], [b["page"] for b in result])
        self.assertEqual(5, warnings[0]["page"])

    def test_short_cover_title_is_not_discarded_as_empty(self):
        text = "小黑政治理论\n专项十套卷\n仅供内部使用"
        blocks, warnings = merge_picture_ocr([], [dict(page=1, kind="text", text=text)], [0])
        self.assertIn("专项十套卷", blocks[0]["text"])
        self.assertTrue(any("少量文字" in w["message"] for w in warnings))

    def test_unimproved_short_recovery_preserves_existing_text(self):
        original = [dict(page=1, kind="text", text="已提取的封面文字内容")]
        actual, _ = merge_picture_ocr(original, [dict(page=1, kind="text", text="小黑政治理论")], [0])
        self.assertEqual(original, actual)


if __name__ == "__main__":
    unittest.main()
