const assert = require('node:assert/strict')
const fs = require('node:fs'), path = require('node:path'), ts = require('typescript')
const code=ts.transpileModule(fs.readFileSync(path.join(__dirname,'../src/utils/download.ts'),'utf8'),{compilerOptions:{module:ts.ModuleKind.CommonJS}}).outputText
const out={};new Function('exports',code)(out)
const name=out.downloadFilename
assert.equal(name('attachment; filename="=?UTF-8?Q?fallback?="; filename*=UTF-8\'\'%E6%8A%A5%E5%90%8D%E8%A1%A8.docx','fallback.md'),'报名表.docx')
assert.equal(name('attachment; filename="form with spaces.doc"','fallback.md'),'form with spaces.doc')
assert.equal(name('attachment; filename="safe.doc"; filename*=UTF-8\'\'%broken','fallback.md'),'safe.doc')
assert.equal(name('', 'actual.xls'),'actual.xls')
assert.equal(name('attachment; filename="../form.docx"','fallback'),'form.docx')
console.log('Download filenames: UTF-8, dual header, spaces, malformed encoding and fallback passed')
