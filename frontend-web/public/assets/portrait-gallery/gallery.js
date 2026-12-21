'use strict';
// All images are local. Local PNGs are decoded directly into canvases.
const el = id => document.getElementById(id);
let german = !navigator.language.startsWith('en');
const t = (de,en) => german ? de : en;
const distances = [744,762,780,802,832,855];
let plane = 2, method = 0, view = 0, external = false;
let loaded = false, offset = 0, zoom = 1;
const wipe = el('wipe');
const stage = el('stage');
const left = el('left'), right = el('right');
const asset = name => name + '.jpg';
const pressed = (button,yes) => button.setAttribute('aria-pressed',String(yes));
function options(id,labels,active,select) {
  const box = el(id);
  const focus = box.contains(document.activeElement);
  box.replaceChildren(...labels.map((label,i) => {
    const b = document.createElement('button');
    b.textContent = label;
    b.onclick = () => { select(i); render(); };
    pressed(b,i===active);
    return b;
  }));
  if (focus) box.children[active].focus({preventScroll:true});
}
function split(n) {
  wipe.value = n;
  const pos = Number(wipe.value);
  stage.style.setProperty('--pos',pos+'%');
  stage.style.setProperty('--crop',((pos-offset)/zoom)+'%');
  el('before').hidden = pos < 28;
  el('after').hidden = pos > 72;
  el('divider').hidden = pos === 0 || pos === 100;
  for (const [id,i] of [['a',100],['both',50],['b',0]]) pressed(el(id),pos===i);
  wipe.setAttribute('aria-valuetext','A '+pos+' %, B '+(100-pos)+' %');
}
function render() {
  const names = [t('Fokusstack','Focus stack'),t('Textur +50','Texture +50'),t('Fokus + HDR','Focus + HDR'),
    t('Tonkurve','Tone curve'),t('Scharfe Referenz','Sharp reference')];
  const info = [
    t('Sechs Fokuslagen, ohne Nachschärfung. An Nase, Mund und linkem Ohr ist der Unterschied am besten zu sehen.',
      'Six focus planes with sharpening off. Inspect the nose, mouth and left ear.'),
    t('Dieselbe Fokusreihe mit Textur 50. Lokaler Kontrast kann auch Rauschen betonen.',
      'The same stack with texture at 50. Local contrast can also emphasize noise.'),
    t('Sechs Fokuslagen und zwei zusätzliche Belichtungen bei 780 mm. A zeigt zum Vergleich dieselbe Tonkurve ohne die zwei Zusatzbilder. Der Unterschied ist klein.',
      'Six planes plus two exposures at 780 mm. A uses the same tone curve without the two extra images. The change is subtle.'),
    t('Sechs Fokuslagen mit Tonkurve, ohne zusätzliche Belichtungen. A zeigt die Einzelaufnahme.',
      'Six planes with tone mapping and no extra exposures. A shows the single exposure.'),
    t('B wurde separat ohne Tiefenunschärfe gerendert. A zeigt den Fokusstack. Achte auf die Kontur des hinteren Ohrs.',
      'B is a separate render without defocus. A shows the focus stack. Check the contour of the far ear.')];
  const fixed = method===2 || method===4;
  const hasImages = !external || loaded;
  const before = external ? t('Vorher','Before') : method===2 ? names[3] : method===4 ? names[0] : distances[plane]+' mm';
  const after = external ? t('Nachher','After') : names[method];
  document.documentElement.lang = german ? 'de':'en';
  const labels = {
    lang:t('EN','DE'),studio:t('3D-Studio','3D studio'),public:t('Öffentliches Bildpaar','Public image pair'),
    title:t('Schärfe im Porträt','Portrait focus'),
    lead:t('Ein 3D-Scan, sechs Fokusebenen. Ziehe die Trennlinie über das Gesicht, um Einzelbild und Ergebnis zu vergleichen.',
      'One 3D scan, six focus planes. Slide across the face to compare the original with the result.'),
    viewLabel:t('Ausschnitt','Inspect'),methodLabel:t('B · Ergebnis','B · Result'),
    focusLabel:t('A · Fokusdistanz in mm','A · Focus distance in mm'),
    source:t('Simulation · 107 mm · f/1,6 · 720 × 864 px. Die Fusion verwendet immer Bild 3 als Anker. Die Auswahl ändert nur den Vergleich.',
      'Simulation · 107 mm · f/1.6 · 720 × 864 px. Image 3 always anchors fusion. Controls only change the comparison.'),
    detail:info[method], before:'A · '+before, after:'B · '+after,
    hint:t('Ziehen oder Pfeiltasten','Drag or use arrow keys'),
    credits:t('Bildnachweis und Grenzen','Credits and limitations'),
    changes:t('Eigene Beleuchtung, Kamera, Fokus- und Belichtungsvarianten in Blender. Fusion mit Photographer und festen Gesichtspunkten. Die geschlossenen Augen des Scans erlauben keine Aussage über Iris, Wimpern oder Blinzeln. Die Belichtungen stammen aus denselben linearen Renderdaten.',
      'Custom lighting, camera, focus and exposure settings in Blender. Photographer fusion with fixed landmarks. Closed eyes cannot test iris detail, eyelashes or blinking. Exposures share the same linear render.'),
    intro:t('Im MFIFB-Paar ist jeweils ein anderes Auge weichgezeichnet. Die Dateien bleiben beim Anbieter. Öffne sie dort, wenn du sie verwenden darfst.',
      'The MFIFB pair has opposite soft eyes. The files remain with the provider. Open them there if permitted.'),
    steps:t('Lade A und B in Photographer unter Portrait → Stack focus across head. Stelle Textur und Licht auf 0, Blend auf 100. Entpacke das Ergebnis oder nutze AymazReplay. Wähle anschließend reference.png und portrait.png zusammen aus.',
      'Load A and B in Photographer under Portrait → Stack focus across head. Use texture and light 0, blend 100. Extract the result or run AymazReplay. Select reference.png and portrait.png together.'),
    choose:t('Lokales Bildpaar öffnen','Open local comparison'),
    dataLabel:t('Messung am Testpaar','Benchmark measurement'),
    data:t('Rechtes Auge · 38,66 → 6,33 Graustufen mittlere Abweichung von Bild A. Der linke Ausschnitt blieb pixelgleich. Diese Werte gelten für den Testlauf mit Referenz B.',
      'Right eye · mean absolute error against A fell from 38.66 to 6.33 gray levels. The left patch was unchanged. These values refer to the benchmark with reference B.'),
    rights:t('Keine eindeutige Freigabe zur Weiterverteilung der Fotos gefunden. Die Galerie liest die zwei ausgewählten Bilder nur lokal. Es erfolgt kein Upload.',
      'No clear redistribution grant found for the photos. The gallery reads the selected files locally without uploading them.')
  };
  Object.entries(labels).forEach(([id,value])=>{ el(id).textContent=value; });
  pressed(el('studio'),!external);
  pressed(el('public'),external);
  el('demo').hidden=external;
  el('local').hidden=!external;
  stage.parentElement.hidden=!hasImages;
  document.querySelector('main').classList.toggle('empty',!hasImages);
  options('views',[t('Gesamt','Full'),t('Nase','Nose'),t('Augen','Eyes'),t('Ohr','Ear'),t('Mund','Mouth')],view,i=>view=i);
  options('methods',names,method,i=>method=i);
  options('planes',distances,plane,i=>plane=i);
  el('planes').hidden=el('focusLabel').hidden=el('source').hidden=fixed;
  el('eyes').hidden=!external||!hasImages;
  if (!hasImages) return;
  if(external) options('eyes',[t('Gesamt','Full'),t('Links','Left'),t('Rechts','Right')],view,i=>view=i);
  const pair = [asset(method===2?'neutral2':method===4?'focus2':'f'+plane+'_0'),
    asset(['focus2','texture2','hdr2','neutral2','f6_0'][method])];
  stage.style.aspectRatio=external?'1':'5/6';
  const [scale,x,y] = (external ? [[1,50,50],[4,51,42],[4,76,42]]
    : [[1,50,50],[3.6,54,48],[2.25,52,40],[3.6,24,46],[4,54,57]])[view];
  zoom=scale;
  offset=50-x*scale;
  [left,right].forEach((photo,i)=>{
    const canvas=el(i?'localB':'localA');
    photo.hidden=external;
    canvas.hidden=!external;
    const img=external?canvas:photo;
    if(!external && photo.getAttribute('src')!==pair[i]) photo.src=pair[i];
    img.style.transform='translate('+offset+'%,'+(50-y*scale)+'%) scale('+scale+')';
    if(external) canvas.setAttribute('aria-label',i?after:before);
    else photo.alt=i?after:before;
  });
  wipe.setAttribute('aria-label',t('Bildvergleich','Image comparison'));
  split(wipe.value);
}
for (const [id,n] of [['a',100],['both',50],['b',0]]) el(id).onclick=()=>split(n);
wipe.oninput=()=>split(wipe.value);
function drag(e) {
  const box=stage.getBoundingClientRect();
  split(Math.round((e.clientX-box.left)*100/box.width));
}
wipe.onpointerdown=e=>{
  if(!e.isPrimary||e.button!==0) return;
  e.preventDefault();
  wipe.focus({preventScroll:true});
  wipe.setPointerCapture(e.pointerId);
  drag(e);
};
wipe.onpointermove=e=>{if(wipe.hasPointerCapture(e.pointerId)) drag(e);};
el('lang').onclick=()=>{german=!german;render();};
for(const id of ['studio','public']) el(id).onclick=()=>{
  external=id==='public'; view=0; split(50); render();
};
const url='https://raw.githubusercontent.com/xingchenzhang/MFIFB/a3cc5104613c97c58e9c9f9da9fd075bd72c12f8/input/aymaz_01/aymaz_01_';
for(const side of ['A','B']){
  const a=document.createElement('a');
  a.href=url+side+'.bmp';a.textContent='MFIFB · '+side+' ↗';a.target='_blank';a.rel='noopener noreferrer';
  el('links').append(a);
}
el('files').onchange=async e=>{
  const selected=[...e.target.files];
  e.target.value='';
  if (!selected.length) return;
  const next=[];
  try {
    if(selected.length!==2) throw Error();
    for(const name of ['reference.png','portrait.png']){
      const file=selected.find(f=>f.name.toLowerCase()===name);
      if(!file || file.size>12000000) throw Error();
      const header=new DataView(await file.slice(0,24).arrayBuffer());
      if(header.getUint32(0)!==0x89504e47 || header.getUint32(4)!==0x0d0a1a0a
         || header.getUint32(12)!==0x49484452 || header.getUint32(16)!==512 || header.getUint32(20)!==512) {
        throw Error();
      }
      const bitmap=await createImageBitmap(file);
      next.push(bitmap);
      if(bitmap.width!==512||bitmap.height!==512) throw Error();
    }
    next.forEach((bitmap,i)=>{
      const ctx=el(i?'localB':'localA').getContext('2d');
      ctx.clearRect(0,0,512,512);
      ctx.drawImage(bitmap,0,0);
    });
    loaded=true;
    el('error').textContent='';
    view=0;split(50);render();
  } catch {
    el('error').textContent=t('Bitte reference.png und portrait.png mit je 512 × 512 Pixeln auswählen.',
      'Select reference.png and portrait.png, each 512 × 512 pixels.');
  } finally {
    next.forEach(bitmap=>bitmap.close());
  }
};
render();
