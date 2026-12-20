import { readFileSync, writeFileSync, cpSync, rmSync, mkdirSync, readdirSync } from 'node:fs';

const out = 'target/browser-src';
rmSync(out, { recursive: true, force: true });
cpSync('java', out, { recursive: true });
const skip = new Set(['Cr3Workers.java', 'CrxWaveletVectors.java', 'CrxLosslessEncoder.java',
  'Cr3PreviewExtractor.java', 'SubbandExtractor.java', 'package-info.java']);

// Fail the build when a JVM-specific implementation changes shape.
function replaceOnce(source, pattern, replacement) {
  const count = typeof pattern === 'string' ? source.split(pattern).length - 1 : source.match(pattern)?.length;
  if (count !== 1) throw Error('Review browser adapter for ' + pattern);
  return source.replace(pattern, replacement);
}

for (const module of ['container', 'codec', 'metadata', 'processing']) {
  const root = '../canon-cr3-' + module + '/src/main/java';
  for (const path of readdirSync(root, { recursive: true })) {
    const name = path.split(/[\\/]/).pop();
    if (module === 'processing' && name !== 'CameraColorMatrixRegistry.java') continue;
    if (!name.endsWith('.java') || skip.has(name)) continue;
    let code = readFileSync(root + '/' + path, 'utf8').replaceAll('\r\n', '\n')
      .replaceAll('javax.imageio.stream.ImageInputStream', 'browser.ImageInputStream')
      .replaceAll('import org.slf4j.Logger;', 'import browser.Log;')
      .replaceAll('import org.slf4j.LoggerFactory;', '')
      .replace(/Logger LOG = LoggerFactory.getLogger\(.*?\);/g, 'Log LOG = new Log();');
    if (name === 'CrxWaveletTile.java') {
      code = replaceOnce(code, /private static VectorKernel load\(\) \{[\s\S]*?\n        \}/g,
        'private static VectorKernel load() { return null; }');
    }
    if (name === 'CrxTrackInput.java') {
      code = replaceOnce(code, /private static final VarHandle BIG_ENDIAN_INT =[\s\S]*?long\[\].class, ByteOrder.BIG_ENDIAN\);/g, '');
      for (const type of ['int', 'long']) {
        const key = type.toUpperCase();
        code = replaceOnce(code, '(' + type + ') BIG_ENDIAN_' + key + '.get(data, ',
          'browser.BigEndian.' + (type === 'int' ? 'word' : 'longWord') + '(data, ');
      }
    }
    mkdirSync(out + '/' + module, { recursive: true });
    writeFileSync(out + '/' + module + '/' + name, code);
  }
}
