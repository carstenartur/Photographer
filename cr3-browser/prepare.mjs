import { readFileSync, writeFileSync, cpSync, rmSync, mkdirSync, readdirSync } from 'node:fs';

const out = 'target/browser-src';
rmSync(out, { recursive: true, force: true });
cpSync('java', out, { recursive: true });
const skip = new Set(['CodecPlatform.java', 'Cr3Workers.java', 'CrxWaveletVectors.java', 'CrxLosslessEncoder.java',
  'Cr3PreviewExtractor.java', 'SubbandExtractor.java', 'package-info.java']);

// The JVM reads resources from its classpath. Embed the same bytes in Wasm.
const dir = '../canon-cr3-processing/src/main/resources/META-INF/lensfun';
cpSync(dir, 'dist/lensfun', { recursive: true });
const choices = readdirSync(dir).filter(n => n.endsWith('.tsv')).sort().map(n =>
  'case "' + n + '" -> ' + JSON.stringify(readFileSync(dir + '/' + n, 'utf8')) + ';');
writeFileSync(out + '/LensResources.java', `package com.photographer.focusstack.cr3.processing;
final class LensResources {
    static java.io.InputStream open(String name) {
        String data = switch (name) {
            ${choices.join('\n            ')}
            default -> throw new IllegalStateException(name);
        };
        return new java.io.ByteArrayInputStream(data.getBytes(java.nio.charset.StandardCharsets.UTF_8));
    }
}
`);

for (const module of ['container', 'codec', 'metadata', 'processing']) {
  const root = '../canon-cr3-' + module + '/src/main/java';
  for (const path of readdirSync(root, { recursive: true })) {
    const name = path.split(/[\\/]/).pop();
    if (module === 'processing' && !['CameraColorMatrixRegistry.java', 'DualIlluminantColorMatrix.java',
      'LensCalibration.java', 'OpticalModel.java', 'ToneModel.java'].includes(name)) continue;
    if (!name.endsWith('.java') || skip.has(name)) continue;
    const code = readFileSync(root + '/' + path, 'utf8').replaceAll('\r\n', '\n')
      .replaceAll('javax.imageio.stream.ImageInputStream', 'browser.ImageInputStream')
      .replaceAll('import org.slf4j.Logger;', 'import browser.Log;')
      .replaceAll('import org.slf4j.LoggerFactory;', '')
      .replace(/Logger LOG = LoggerFactory.getLogger\(.*?\);/g, 'Log LOG = new Log();');
    mkdirSync(out + '/' + module, { recursive: true });
    writeFileSync(out + '/' + module + '/' + name, code);
  }
}
