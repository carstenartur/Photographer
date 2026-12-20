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
    if (module === 'processing' && !['CameraColorMatrixRegistry.java', 'DualIlluminantColorMatrix.java',
      'LensProfiles.java', 'OpticalCorrection.java', 'CameraToneCurve.java'].includes(name)) continue;
    if (!name.endsWith('.java') || skip.has(name)) continue;
    let code = readFileSync(root + '/' + path, 'utf8').replaceAll('\r\n', '\n')
      .replaceAll('javax.imageio.stream.ImageInputStream', 'browser.ImageInputStream')
      .replaceAll('import org.slf4j.Logger;', 'import browser.Log;')
      .replaceAll('import org.slf4j.LoggerFactory;', '')
      .replace(/Logger LOG = LoggerFactory.getLogger\(.*?\);/g, 'Log LOG = new Log();');
    if (name === 'LensProfiles.java') {
      // TeaVM cannot discover resources selected dynamically by camera metadata.
      const dir = '../canon-cr3-processing/src/main/resources/META-INF/lensfun';
      cpSync(dir, 'dist/lensfun', { recursive: true });
      const choices = readdirSync(dir).filter(n => n.endsWith('.tsv')).sort().map(n =>
        'case "' + n + '" -> ' + JSON.stringify(readFileSync(dir + '/' + n, 'utf8')) + ';');
      code = replaceOnce(code, /var stream = LensProfiles.class.getResourceAsStream.*;/g,
        'String data = switch (name) { ' + choices.join(' ') +
        ' default -> throw new IllegalStateException(name); };' +
        'var stream = new java.io.ByteArrayInputStream(data.getBytes(StandardCharsets.UTF_8));');
    }
    if (name === 'OpticalCorrection.java') {
      // Keep the original frame and crop solver, omit AWT raster rendering.
      const record = code.indexOf('public record OpticalCorrection');
      const workspace = code.indexOf('    /**\n     * Conservatively estimates', record);
      const mapping = code.indexOf('    double distortionScale(');
      const tiles = code.indexOf('        // A 28-pixel');
      if (!(record >= 0 && record < workspace && workspace < mapping && mapping < tiles)) {
        throw Error('Review browser optical model and crop solver boundaries');
      }
      code = code.slice(0, code.indexOf('import ')) +
        code.slice(record, workspace) + code.slice(mapping, tiles) +
        '    } public double crop(int w, int h) { return new Frame(w, h, 1).cropScale(); } }';
    }
    if (name === 'CameraToneCurve.java') {
      code = code.slice(0, code.indexOf('import ')) +
        code.slice(code.indexOf('public final class CameraToneCurve'), code.indexOf('    private CameraToneCurve')) +
        code.slice(code.indexOf('    public static boolean supports'), code.indexOf('    /**', code.indexOf('    public static boolean supports'))) +
        code.slice(code.indexOf('    static double mapPeak'), code.indexOf('    /**', code.indexOf('    static double mapPeak'))) + '}';
    }
    if (name === 'CrxNativeLosslessPlane.java') {
      // A prediction row uses zigzag exclusively. Keep the validation and
      // fallback paths in the shared code, avoid the enum dispatch per site.
      code = replaceOnce(code,
        'CrxResidualSignMapper.decode(unsigned, CrxResidualSignMapper.Mapping.ZIG_ZAG)',
        '((unsigned >>> 1) ^ -(unsigned & 1))');
      // Branchless MED and absolute gradient on bounded 21-bit coefficients.
      code = replaceOnce(code, 'prediction = CrxMedPredictor.med(left, above, aboveLeft);', `
                int delta = left - above;
                int low = above + (delta & (delta >> 31));
                int high = left - (delta & (delta >> 31));
                int below = aboveLeft - low;
                int middle = aboveLeft - (below & (below >> 31));
                int excess = high - middle;
                prediction = left + above - middle - (excess & (excess >> 31));`);
      code = replaceOnce(code,
        'k = CrxEntropyState.predictionWidth(k, unsigned, Math.abs(aboveRight - above));', `
            int gradient = aboveRight - above;
            int sign = gradient >> 31;
            k = CrxEntropyState.predictionWidth(k, unsigned, (gradient ^ sign) - sign);`);
    }
    if (name === 'CrxEntropyState.java') {
      code = replaceOnce(code, 'Math.min(halfUnits, 12)', '(halfUnits < 12 ? halfUnits : 12)');
    }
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
