import ProfileLibrary from '../components/liveview/ProfileLibrary';
import { useEffect, useRef, useState } from 'react';
import { Link, useParams } from 'react-router-dom';
import { parseProfile } from '../components/liveview/rawProfile';
import { useCalibration } from '../components/liveview/useCalibration';
import CalibrationWizard from '../components/liveview/CalibrationWizard';
import PreviewStage from '../components/liveview/PreviewStage';
import { aspects, defaultGuides, readPresets } from '../components/liveview/geometry';

function CameraDisplay({ id }) {
  const [mode,setMode] = useState('Off');
  const [limit,setLimit] = useState(245);
  const [manual,setProfile] = useState(null);
  const [automatic,setAutomatic] = useState(true);
  const [warning,setWarning] = useState(90);
  const [profileError,setProfileError] = useState('');
  const request = useRef(0);

  async function loadProfile(file) {
    setAutomatic(false);
    const ticket = ++request.current;
    setProfile(null);
    setProfileError('');
    setMode(old => old === 'RAW zebra' ? 'Off' : old);
    if (!file) return;
    try {
      if (file.size > 65536) throw Error();
      const next = parseProfile(await file.text(),id);
      if (request.current === ticket) setProfile(next);
    } catch {
      if (request.current === ticket) setProfileError('Choose a valid live calibration for this camera ID (up to 64 KiB).');
    }
  }
  const [calibrating,setCalibrating] = useState(false);
  const [enabled,setEnabled] = useState(true);
  const match = useCalibration(id,automatic && enabled && !calibrating);
  const profile = automatic ? match?.profile : manual;
  const [guides,setGuides] = useState(defaultGuides);
  const [presets,setPresets] = useState(() => readPresets(id));
  const [name,setName] = useState('');
  const [reference,setReference] = useState('');
  const [message,setMessage] = useState('');
  const fileInput = useRef(null);
  const referenceUrls = useRef(new Set());
  const selection = useRef(0);

  useEffect(() => {
    const urls = referenceUrls.current;
    return () => {
      urls.forEach(url => URL.revokeObjectURL(url));
      urls.clear();
    };
  },[]);

  function change(key,value) { setGuides(old => ({ ...old,[key]:value })); }

  function discardReference() {
    selection.current++;
    referenceUrls.current.forEach(url => URL.revokeObjectURL(url));
    referenceUrls.current.clear();
    setReference('');
    fileInput.current.value = '';
  }
  async function loadReference(file) {
    if (!file) return;
    discardReference();
    const version = selection.current;
    if (!['image/jpeg','image/png','image/webp'].includes(file.type) || file.size > 20*1024*1024) {
      setMessage('Choose a JPEG, PNG or WebP up to 20 MiB.');
      return;
    }
    const url = URL.createObjectURL(file);
    referenceUrls.current.add(url);
    const img = new Image();
    img.src = url;
    try {
      await img.decode();
      if (version === selection.current && referenceUrls.current.has(url)) { setReference(url); setMessage(''); }
    } catch {
      if (version === selection.current && referenceUrls.current.has(url)) {
        discardReference();
        setMessage('The reference image could not be decoded.');
      }
    }
  }
  function save() {
    const title = name.trim();
    if (!title) return;
    const updated = [...presets.filter(p => p.name !== title),{ ...guides, name:title }];
    if (updated.length > 20) { setMessage('This camera already has 20 saved presets. Reuse an existing name.'); return; }
    try {
      localStorage.setItem('camera-guides:' + id,JSON.stringify(updated));
      setPresets(updated);
      setMessage('Preset saved.');
    } catch { setMessage('This browser could not save the preset.'); }
  }
  function selectPreset(title) {
    const preset = presets.find(p => p.name === title);
    if (!preset) return;
    const {name: savedName,...settings} = preset;
    setName(savedName);
    setGuides(settings);
  }

  return <section className="camera-live">
    <Link to="/cameras">Cameras</Link>
    <header className="camera-live-heading"><div><h1>Live view</h1><p>{id}</p></div>
      <button type="button" disabled={calibrating} onClick={() => setEnabled(!enabled)}>{enabled ? 'Stop preview' : 'Start preview'}</button>
    </header>
    <PreviewStage profile={profile} warning={warning} mode={mode === 'RAW zebra' && !profile ? 'Off' : mode} limit={limit} id={id} enabled={enabled && !calibrating} guides={guides} reference={reference}/>
    <ProfileLibrary id={id} disabled={calibrating}/>
    <div className="camera-live-controls">
      <fieldset><legend>Preview analysis</legend>
        <label>Display aid <select value={mode} onChange={e => setMode(e.target.value)}>
          {['Off','Zebra','Focus peaking','False colour','RGB histogram','Waveform',...(profile || mode === 'RAW zebra' ? ['RAW zebra'] : [])].map(m => <option key={m}>{m}</option>)}
        </select></label>
        <label><input type="checkbox" checked={automatic} disabled={calibrating} onChange={e => {
          request.current++;
          setAutomatic(e.target.checked);
          setProfile(null);
          setProfileError('');
        }}/> Match camera, ISO and aperture automatically</label>
        {automatic && !profile && <small>No verified match. RAW zebra inactive.</small>}
        {match && <small>Server profile · <a download="live.json" href={'data:application/json,' + encodeURIComponent(match.files.live)}>Live</a>
          {' · '}<a download="sensor.json" href={'data:application/json,' + encodeURIComponent(match.files.sensor)}>Sensor</a></small>}
        <label>RAW calibration <input type="file" accept=".json" disabled={calibrating} onChange={e => void loadProfile(e.target.files[0])}/></label>
        {profileError && <p role="alert">{profileError}</p>}
        {profile && <small>{profile.model} · ISO {profile.iso} · f/{profile.aperture}. Verify these settings, picture style and white balance before selecting RAW zebra. Maximum validation RMSE {(Math.max(...profile.errors)*100).toFixed(1)}% of full scale.</small>}
        {mode === 'RAW zebra' && <label>Estimated RAW threshold · {warning}%
          <input type="range" min="70" max="95" value={warning} onChange={e => setWarning(Number(e.target.value))}/>
        </label>}
        {mode !== 'Off' && mode !== 'RAW zebra' && <>
          <label>Highlight threshold · {limit}<input type="range" min="200" max="255" value={limit}
            onChange={e => setLimit(Number(e.target.value))}/></label>
          <small>Sampled preview values, 0–255. RAW headroom may differ.</small>
          {mode === 'False colour' && <small>Luma · violet ≤5, blue 6–49, grey 50–189, yellow up to threshold, red at and above.</small>}
          {mode === 'Focus peaking' && <small>Green marks local contrast. Check fine focus at full resolution.</small>}
        </>}
      </fieldset>
      <CalibrationWizard id={id} pause={setCalibrating} apply={() => {
        request.current++;
        setProfileError('');
        setAutomatic(true);
        setProfile(null);
        setMode('RAW zebra');
      }}/>
      <fieldset><legend>Framing guides</legend>
        <label>Crop aspect <select value={guides.aspect} onChange={e => change('aspect',e.target.value)}>
          {aspects.map(a => <option key={a}>{a}</option>)}</select></label>
        <label>Grid <select value={guides.grid} onChange={e => change('grid',e.target.value)}>
          {['None','Thirds','Center'].map(g => <option key={g}>{g}</option>)}</select></label>
        <label>Safe margin <select value={guides.safe} onChange={e => change('safe',Number(e.target.value))}>
          {[0,5,10].map(n => <option key={n} value={n}>{n}%</option>)}</select></label>
        <label><input type="checkbox" checked={guides.portrait} onChange={e => change('portrait',e.target.checked)}/> Portrait eye line</label>
        <button type="button" onClick={() => setGuides(defaultGuides)}>Reset guides</button>
      </fieldset>
      <fieldset><legend>Reference image</legend>
        <label>Local reference <input ref={fileInput} type="file" accept="image/jpeg,image/png,image/webp"
          onChange={e => void loadReference(e.target.files?.[0])}/></label>
        <label>Opacity · {guides.opacity}% <input type="range" min="0" max="100" value={guides.opacity}
          onChange={e => change('opacity',Number(e.target.value))}/></label>
        {reference && <button type="button" onClick={discardReference}>Remove reference</button>}
      </fieldset>
      <fieldset><legend>Display presets</legend>
        <label>Saved presets <select value="" onChange={e => selectPreset(e.target.value)}>
          <option value="">Choose a preset</option>{presets.map(p => <option key={p.name}>{p.name}</option>)}</select></label>
        <label>Preset name <input maxLength={60} value={name} onChange={e => setName(e.target.value)}/></label>
        <button type="button" disabled={!name.trim()} onClick={save}>Save preset</button>
      </fieldset>
    </div>
    {message && <p role="status">{message}</p>}
    <a href={'/obs?' + new URLSearchParams({camera:id})} target="_blank" rel="noreferrer">Open OBS source</a>
  </section>;
}

export default function CameraLiveView() {
  const {id} = useParams();
  return <CameraDisplay key={id} id={id}/>;
}
