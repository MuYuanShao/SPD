#!/usr/bin/env node
// PRD 同步自动化：
//   check   校验 PRD 与代码基线/审计清单的一致性（默认，失败退出 1）
//   sync    自动修正可确定的部分：数据库基线、FR/Q 计数
//   ingest  从审计报告中的「## PRD 同步项」表格生成/追加 Q 清单（默认 dry-run，--write 落盘）
//
// 语义性改写（把审计结论改写成章节规则）仍需评审，脚本只保证结构、编号与计数不漂移。

import { readFile, writeFile, readdir } from 'node:fs/promises';
import { existsSync } from 'node:fs';
import { join } from 'node:path';

const mode = (process.argv[2] || 'check').toLowerCase();
const rest = process.argv.slice(3);
const writeRequested = rest.includes('--write');
const prdPath = process.env.PRD_FILE || join('docs', 'business', '院内SPD系统产品需求文档.md');
const migrationDir = process.env.PRD_MIGRATION_DIR || join('backend', 'src', 'main', 'resources', 'db', 'migration');

const fail = (message) => {
  console.error(`[prd-sync] ${message}`);
  process.exitCode = 1;
};

function splitLines(text) {
  const eol = text.includes('\r\n') ? '\r\n' : '\n';
  return { lines: text.split(/\r?\n/), eol };
}

function isFence(line) {
  return /^\s*```/.test(line);
}

function nonFencedRows(lines) {
  const rows = [];
  let inFence = false;
  lines.forEach((line, index) => {
    if (isFence(line)) {
      inFence = !inFence;
      return;
    }
    if (!inFence && /^\|/.test(line)) rows.push({ index, line });
  });
  return rows;
}

function cells(line) {
  return line
    .split('|')
    .slice(1, -1)
    .map((cell) => cell.trim());
}

function sectionRange(lines, heading) {
  const start = lines.findIndex((line) => heading.test(line));
  if (start < 0) return null;
  let end = lines.length;
  for (let i = start + 1; i < lines.length; i += 1) {
    if (/^##\s/.test(lines[i])) {
      end = i;
      break;
    }
  }
  return { start, end };
}

async function latestMigration() {
  if (!existsSync(migrationDir)) throw new Error(`找不到迁移目录：${migrationDir}`);
  const files = await readdir(migrationDir);
  const migrations = files
    .map((name) => {
      const match = /^V(\d+)__(.+)\.sql$/.exec(name);
      return match ? { number: Number(match[1]), name } : null;
    })
    .filter(Boolean)
    .sort((a, b) => a.number - b.number);
  if (migrations.length === 0) throw new Error(`迁移目录中没有 V*.sql：${migrationDir}`);
  return migrations[migrations.length - 1];
}

function analyze(lines) {
  const rows = nonFencedRows(lines);
  const frRows = rows.filter(({ line }) => /^\| FR-[A-Z]+-\d+ \|/.test(line));
  const qRows = rows.filter(({ line }) => /^\| Q-\d{2} \|/.test(line));
  const acRows = rows.filter(({ line }) => /^\| AC-\d+ \|/.test(line));

  const frIds = frRows.map(({ line }) => cells(line)[0]);
  const qIds = qRows.map(({ line }) => cells(line)[0]);
  const qPriorities = qRows.map(({ line }) => cells(line).at(-1));
  const qTexts = qRows.map(({ line }) => cells(line)[1]);
  const acIds = acRows.map(({ line }) => cells(line)[0]);

  const headerVersion = /^\| 文档版本 \| (v[\d.]+)/m.exec(lines.join('\n'))?.[1] ?? null;
  const baseline = /^\| 数据库基线 \| Flyway `([^`]+)`/m.exec(lines.join('\n'))?.[1] ?? null;
  const summary = lines.join('\n');
  const declaredFr = Number(/(\d+)\s*条功能需求（FR）/.exec(summary)?.[1] ?? NaN);
  const declaredQ = Number(/(\d+)\s*项待确认差距（Q）/.exec(summary)?.[1] ?? NaN);

  const revision = sectionRange(lines, /^### 1\.4 /);
  const revisionVersions = revision
    ? lines
        .slice(revision.start, revision.end)
        .map((line) => /^\| (v[\d.]+) \|/.exec(line)?.[1])
        .filter(Boolean)
    : [];

  const gap = sectionRange(lines, /^### 10\.3 /);
  const order = sectionRange(lines, /^### 10\.4 /);
  const orderQs = order
    ? (lines.slice(order.start, order.end).join('\n').match(/Q-\d{2}/g) ?? [])
    : [];

  const bodyRefs = new Set(summary.match(/Q-\d{2}/g) ?? []);

  const tableProblems = [];
  let block = [];
  let inFence = false;
  const flush = () => {
    if (block.length > 1) {
      const shapes = new Set(block.map(({ pipes }) => pipes));
      if (shapes.size > 1) tableProblems.push(`表格列数不一致（起始行 ${block[0].index + 1}）`);
    }
    block = [];
  };
  lines.forEach((line, index) => {
    if (isFence(line)) {
      inFence = !inFence;
      flush();
      return;
    }
    if (!inFence && /^\|/.test(line)) {
      const pipes = (line.match(/\|/g) || []).length;
      block.push({ index, pipes });
    } else {
      flush();
    }
  });
  flush();

  return {
    rows,
    frIds,
    qIds,
    qPriorities,
    qTexts,
    acIds,
    headerVersion,
    baseline,
    declaredFr,
    declaredQ,
    revisionVersions,
    gap,
    orderQs,
    bodyRefs,
    tableProblems,
  };
}

function checkData(data, latest) {
  const problems = [];
  const add = (message) => problems.push(message);

  if (!data.baseline) add('头部缺少「数据库基线」字段');
  else if (data.baseline !== latest.name) {
    add(`数据库基线过旧：PRD 为 ${data.baseline}，最新迁移为 ${latest.name}`);
  }
  if (data.baseline && !existsSync(join(migrationDir, data.baseline))) {
    add(`PRD 基线迁移文件不存在：${data.baseline}`);
  }

  const uniqueFr = new Set(data.frIds);
  if (uniqueFr.size !== data.frIds.length) add(`FR 编号重复：${data.frIds.length} 行 / ${uniqueFr.size} 个唯一编号`);
  if (Number.isFinite(data.declaredFr) && data.declaredFr !== data.frIds.length) {
    add(`FR 计数不一致：正文声明 ${data.declaredFr}，实际 ${data.frIds.length}`);
  }
  if (Number.isFinite(data.declaredQ) && data.declaredQ !== data.qIds.length) {
    add(`Q 计数不一致：正文声明 ${data.declaredQ}，实际 ${data.qIds.length}`);
  }

  if (data.qIds.length > 0) {
    const numbers = data.qIds.map((id) => Number(id.slice(2)));
    const expected = Array.from({ length: data.qIds.length }, (_, i) => i + 1);
    const missing = expected.filter((n) => !numbers.includes(n));
    const extra = numbers.filter((n) => !expected.includes(n));
    if (missing.length || extra.length) {
      add(`Q 编号不连续：缺少 ${missing.join(',') || '无'}；越界 ${extra.join(',') || '无'}`);
    }
    const badPriority = data.qIds.filter((_, i) => !/^P[012]$/.test(data.qPriorities[i] ?? ''));
    if (badPriority.length) add(`Q 优先级非法（应为 P0/P1/P2）：${badPriority.join(',')}`);
  }

  if (data.orderQs.length > 0) {
    const included = new Set(data.orderQs);
    const missing = data.qIds.filter((id) => !included.has(id));
    const unknown = [...included].filter((id) => !data.qIds.includes(id));
    if (missing.length) add(`10.4 迭代顺序未覆盖：${missing.join('、')}`);
    if (unknown.length) add(`10.4 引用了不存在的 Q：${unknown.join('、')}`);
  } else if (data.qIds.length > 0) {
    add('未找到 10.4 迭代顺序中的 Q 清单');
  }

  const dangling = [...data.bodyRefs].filter((id) => !data.qIds.includes(id));
  if (dangling.length) add(`正文引用了未定义的 Q：${dangling.join('、')}`);

  if (data.acIds.length > 0) {
    const acNumbers = data.acIds.map((id) => Number(id.slice(3)));
    const expected = Array.from({ length: data.acIds.length }, (_, i) => i + 1);
    const missing = expected.filter((n) => !acNumbers.includes(n));
    if (missing.length) add(`AC 编号不连续：缺少 AC-${missing.map((n) => String(n).padStart(2, '0')).join(', AC-')}`);
  }

  if (data.headerVersion && data.revisionVersions.length > 0) {
    const latestVersion = data.revisionVersions[data.revisionVersions.length - 1];
    if (latestVersion !== data.headerVersion) {
      add(`修订记录最新版本 ${latestVersion} 与头部版本 ${data.headerVersion} 不一致`);
    }
  }
  data.tableProblems.forEach((message) => add(message));

  return problems;
}

async function readPrd() {
  if (!existsSync(prdPath)) throw new Error(`找不到 PRD：${prdPath}`);
  const text = await readFile(prdPath, 'utf8');
  return { text, ...splitLines(text) };
}

async function runCheck() {
  const latest = await latestMigration();
  const { lines } = await readPrd();
  const data = analyze(lines);
  const problems = checkData(data, latest);
  if (problems.length) {
    fail(`校验失败（${problems.length} 项）：`);
    problems.forEach((message) => console.error(`  - ${message}`));
    console.error('[prd-sync] 可先运行 `npm run sync:prd` 修正基线与计数，再人工处理其余项。');
    return false;
  }
  console.log(
    `[prd-sync] 校验通过：FR ${data.frIds.length} 条、Q ${data.qIds.length} 项、AC ${data.acIds.length} 条、基线 ${data.baseline}`,
  );
  return true;
}

async function runSync() {
  const latest = await latestMigration();
  const { lines, eol } = await readPrd();
  const data = analyze(lines);
  let changed = 0;

  const replaceLine = (predicate, replacement) => {
    for (let i = 0; i < lines.length; i += 1) {
      if (predicate(lines[i])) {
        if (lines[i] !== replacement) {
          lines[i] = replacement;
          changed += 1;
        }
        return;
      }
    }
  };

  replaceLine(
    (line) => /^\| 数据库基线 \| Flyway `/.test(line),
    `| 数据库基线 | Flyway \`${latest.name}\` |`,
  );
  replaceLine(
    (line) => /条功能需求（FR）/.test(line),
    lines.find((line) => /条功能需求（FR）/.test(line))?.replace(/\*\*\d+ 条功能需求（FR）\*\*/, `**${data.frIds.length} 条功能需求（FR）**`) ?? '',
  );
  replaceLine(
    (line) => /项待确认差距（Q）/.test(line),
    lines.find((line) => /项待确认差距（Q）/.test(line))?.replace(/\*\*\d+ 项待确认差距（Q）\*\*/, `**${data.qIds.length} 项待确认差距（Q）**`) ?? '',
  );

  if (changed === 0) {
    console.log('[prd-sync] 已是最新：基线与计数无需修正');
  } else {
    await writeFile(prdPath, lines.join(eol), 'utf8');
    console.log(`[prd-sync] 已同步 ${changed} 处（基线 ${latest.name}，FR ${data.frIds.length}，Q ${data.qIds.length}）`);
  }
  await runCheck();
}

function parseSyncTable(lines, start) {
  const tableRows = [];
  let index = start;
  while (index < lines.length && !/^##\s/.test(lines[index]) && !/^###\s/.test(lines[index])) {
    if (/^\|/.test(lines[index])) tableRows.push(lines[index]);
    index += 1;
  }
  if (tableRows.length < 2) return [];
  const header = cells(tableRows[0]).map((cell) => cell.replace(/\s+/g, ''));
  const columns = {
    priority: header.findIndex((cell) => cell.includes('优先级')),
    chapter: header.findIndex((cell) => cell.includes('章节')),
    problem: header.findIndex((cell) => cell.includes('问题')),
    impact: header.findIndex((cell) => cell.includes('影响')),
    advice: header.findIndex((cell) => cell.includes('建议')),
  };
  if (columns.priority < 0 || columns.problem < 0) return [];
  const items = [];
  for (const row of tableRows.slice(2)) {
    const values = cells(row);
    const priority = values[columns.priority] ?? '';
    const problem = values[columns.problem] ?? '';
    if (!problem || !/^P[012]$/.test(priority)) continue;
    items.push({
      priority,
      chapter: columns.chapter >= 0 ? values[columns.chapter] ?? '' : '',
      problem,
      impact: columns.impact >= 0 ? values[columns.impact] ?? '' : '',
      advice: columns.advice >= 0 ? values[columns.advice] ?? '' : '',
    });
  }
  return items;
}

function escapeCell(value) {
  return String(value).replace(/\|/g, '／').replace(/\s+/g, ' ').trim();
}

function addToOrder(lines, qNumber, priority) {
  const order = sectionRange(lines, /^### 10\.4 /);
  if (!order) return false;
  const id = `Q-${String(qNumber).padStart(2, '0')}`;
  for (let i = order.start; i < order.end; i += 1) {
    const match = /^(\d+)\. \*\*(P[012])([^*]*)\*\*：(.+)。\s*$/.exec(lines[i]);
    if (!match) continue;
    if (match[2] !== priority) continue;
    const current = (match[4].match(/Q-\d{2}/g) ?? []).concat(id);
    const numbers = [...new Set(current)].map((q) => Number(q.slice(2))).sort((a, b) => a - b);
    const list = numbers.map((n) => `Q-${String(n).padStart(2, '0')}`).join('、');
    lines[i] = `${match[1]}. **${match[2]}${match[3]}**：${list}。`;
    return true;
  }
  return false;
}

async function runIngest() {
  const auditArg = rest.find((arg) => !arg.startsWith('--'));
  if (!auditArg) throw new Error('用法：node scripts/prd-sync.mjs ingest <审计报告.md> [--write]');
  if (!existsSync(auditArg)) throw new Error(`找不到审计报告：${auditArg}`);
  const auditText = await readFile(auditArg, 'utf8');
  const auditLines = auditText.split(/\r?\n/);
  const sectionStart = auditLines.findIndex((line) => /^## PRD 同步项/.test(line));
  if (sectionStart < 0) {
    throw new Error('审计报告缺少「## PRD 同步项」表格，无法自动入库');
  }
  const items = parseSyncTable(auditLines, sectionStart + 1);
  if (items.length === 0) throw new Error('「## PRD 同步项」中没有可入库的行（需要 P0/P1/P2 + 问题）');

  const { lines, eol } = await readPrd();
  const data = analyze(lines);
  const existing = new Set(data.qTexts.map((text) => text.replace(/\s+/g, '')));
  const pending = items.filter((item) => !existing.has(item.problem.replace(/\s+/g, '')));
  if (pending.length === 0) {
    console.log('[prd-sync] 审计项已存在于 Q 清单，无需入库');
    return;
  }

  let next = data.qIds.length + 1;
  const newRows = pending.map((item) => {
    const id = `Q-${String(next).padStart(2, '0')}`;
    next += 1;
    return {
      id,
      row: `| ${id} | ${escapeCell(item.problem)} | ${escapeCell(item.impact) || '待补充'} | ${escapeCell(item.advice) || '待评审'} | ${item.priority} |`,
      priority: item.priority,
    };
  });

  console.log(`[prd-sync] 待入库 ${newRows.length} 项：`);
  newRows.forEach(({ id, row, priority }) => console.log(`  ${id} (${priority}) ${row.split('|')[2].trim()}`));
  if (!writeRequested) {
    console.log('[prd-sync] dry-run：追加 --write 落盘');
    return;
  }

  const lastQ = [...data.rows].reverse().find(({ line }) => /^\| Q-\d{2} \|/.test(line));
  if (!lastQ) throw new Error('未找到 10.3 Q 清单的表格结尾');
  lines.splice(lastQ.index + 1, 0, ...newRows.map(({ row }) => row));

  const maxBefore = data.qIds.length;
  newRows.forEach(({ priority }, offset) => addToOrder(lines, maxBefore + offset + 1, priority));

  const summaryLine = lines.find((line) => /项待确认差距（Q）/.test(line));
  if (summaryLine) {
    const replacement = summaryLine.replace(/\*\*\d+ 项待确认差距（Q）\*\*/, `**${data.qIds.length + newRows.length} 项待确认差距（Q）**`);
    lines[lines.indexOf(summaryLine)] = replacement;
  }

  await writeFile(prdPath, lines.join(eol), 'utf8');
  console.log(`[prd-sync] 已写入 ${newRows.length} 项并更新 10.4 与计数`);
  await runCheck();
}

async function main() {
  try {
    if (mode === 'check') await runCheck();
    else if (mode === 'sync') await runSync();
    else if (mode === 'ingest') await runIngest();
    else {
      throw new Error(`未知模式：${mode}（支持 check / sync / ingest）`);
    }
  } catch (error) {
    fail(error?.message ?? String(error));
  }
}

await main();
