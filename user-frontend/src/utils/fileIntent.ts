export interface ConversationFile { id: string; name: string }

export function attachmentSuggestions(files: ConversationFile[]) {
  const names = files.map(f => `「${f.name}」`).join('、')
  if (files.some(f => /\.(xlsx?|csv)$/i.test(f.name))) return [
    { label: '分析表格', prompt: `请分析这些文件中的表格：${names}。先检查列名与数据，选择有意义的统计，生成 Excel 和图表。` },
    { label: '检查数据', prompt: `请检查 ${names} 的表格结构、缺失值与重复记录，先说明问题，不修改文件。` },
  ]
  return [
    { label: '总结内容', prompt: `请总结 ${names} 的主要内容，保留关键依据。` },
    { label: '提取信息', prompt: `我想从 ${names} 提取信息。请先询问我需要哪些字段，再执行。` },
    ...(files.length > 1 && files.every(f => /\.pdf$/i.test(f.name))
      ? [{ label: '合并 PDF', prompt: `请按上传顺序将 ${names} 合并成一个可下载的 PDF。` }]
      : files.length === 1 && /\.pdf$/i.test(files[0].name)
        ? [{ label: '整理页面', prompt: `我想整理 ${names} 的页面。请先询问我要提取、拆分还是旋转，以及页码范围。` }]
        : []),
  ]
}
