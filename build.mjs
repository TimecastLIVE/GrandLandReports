import fs from 'node:fs';
import path from 'node:path';
import { execFileSync } from 'node:child_process';
import { fileURLToPath } from 'node:url';

const __dirname = path.dirname(fileURLToPath(import.meta.url));
const buildDir = path.join(__dirname, 'build', 'classes');
const distDir = path.join(__dirname, 'dist');
fs.rmSync(buildDir, { recursive: true, force: true });
fs.mkdirSync(buildDir, { recursive: true });
fs.mkdirSync(distDir, { recursive: true });

const libsDir = path.join(__dirname, '..', 'GDTaxRunner', 'libs');
const libs = fs.readdirSync(libsDir)
  .filter((f) => f.endsWith('.jar'))
  .map((f) => path.join(libsDir, f))
  .join(path.delimiter);
const srcFile = path.join(__dirname, 'src', 'java', 'com', 'grandland', 'reports', 'GrandLandReportsPlugin.java');

console.log('Compiling GrandLandReportsPlugin.java...');
execFileSync('javac', [
  '--release', '17',
  '-encoding', 'UTF-8',
  '-cp', libs,
  '-d', buildDir,
  srcFile,
], { stdio: 'inherit' });

for (const file of fs.readdirSync(path.join(__dirname, 'src', 'resources'))) {
  fs.copyFileSync(
    path.join(buildDir, file).replace(buildDir, path.join(__dirname, 'src', 'resources')),
    path.join(buildDir, file)
  );
}

const pluginYml = fs.readFileSync(path.join(__dirname, 'src', 'resources', 'plugin.yml'), 'utf8');
const versionMatch = pluginYml.match(/^version:\s*['"]?([^'"\r\n]+)['"]?/m);
const version = versionMatch ? versionMatch[1].trim() : '1.1.2';

const outJar = path.join(distDir, `GrandLandReports-${version}.jar`);
console.log('Packaging', outJar);
execFileSync('jar', ['cf', outJar, '-C', buildDir, '.'], { stdio: 'inherit' });
console.log('Built:', outJar, `(${fs.statSync(outJar).size} bytes)`);
