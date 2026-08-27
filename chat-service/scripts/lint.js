const fs = require('node:fs');
const path = require('node:path');
const { spawnSync } = require('node:child_process');

function javascriptFiles(directory) {
  return fs.readdirSync(directory, { withFileTypes: true }).flatMap(entry => {
    const entryPath = path.join(directory, entry.name);
    if (entry.isDirectory()) return javascriptFiles(entryPath);
    return entry.name.endsWith('.js') ? [entryPath] : [];
  });
}

const files = [...javascriptFiles(path.resolve(__dirname, '..', 'src')), ...javascriptFiles(path.resolve(__dirname, '..', 'test'))];
const failures = files.filter(file => spawnSync(process.execPath, ['--check', file], { stdio: 'inherit' }).status !== 0);

if (failures.length > 0) {
  process.exitCode = 1;
} else {
  console.log(`PASS: Node syntax lint (${files.length} files)`);
}
