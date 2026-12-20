const statuses = new Set(['AVAILABLE','ADVERTISED_ONLY','UNSUPPORTED','TEMPORARILY_UNAVAILABLE',
  'ADVERTISED_NOT_IMPLEMENTED','METHOD_METADATA_UNKNOWN']);
function token(value) {
  if (typeof value !== 'string' || !/^[\w.-]{1,120}$/.test(value)) throw Error('Invalid operation or condition');
  return value;
}
function methods(values) {
  if (!Array.isArray(values) || values.length > 16) throw Error('Invalid methods');
  return [...new Set(values.map(token))].sort();
}
function label(value) {
  if (typeof value !== 'string' || value.length > 200) throw Error('Invalid camera label');
  return value;
}

// Deliberately project only the fields required by the comparison.
export function report(snapshot, mode) {
  if (!Array.isArray(snapshot.capabilities) || snapshot.capabilities.length > 4096) throw Error('Invalid report size');
  const ids = new Set();
  const capabilities = snapshot.capabilities.map(row => {
    if (!statuses.has(row.availability) || ids.has(row.id)) throw Error('Invalid or duplicate capability');
    ids.add(row.id);
    return { id:token(row.id), availability:row.availability, condition:row.condition ? token(row.condition) : null,
      requiredMethods:methods(row.requiredMethods), methodMetadataKnown:row.methodMetadataKnown === true,
      advertisedMethods:methods(row.advertisedMethods), advertised:row.advertised === true,
      implemented:row.implemented === true };
  });
  const transport = snapshot.catalogAvailable ? 'CCAPI' :
    capabilities.some(c => c.id.startsWith('ptp-')) ? 'PTP' : 'Unknown';
  return { schema:'photographer.camera/1', model:label(snapshot.model), firmwareVersion:label(snapshot.firmwareVersion),
    mode:label(mode), transport, catalogAvailable:snapshot.catalogAvailable === true, capabilities };
}

export function differences(before, after) {
  const index = data => new Map(data.capabilities.map(row => [row.id, row]));
  const a = index(before), b = index(after);
  return [...new Set([...a.keys(), ...b.keys()])].sort().flatMap(id => {
    const old = a.get(id), current = b.get(id);
    if (!old || !current) return [[id,'Operation',old ? old.availability : 'Absent',current ? current.availability : 'Absent']];
    return Object.keys(old).filter(k => JSON.stringify(old[k]) !== JSON.stringify(current[k]))
      .map(k => [id,k,String(old[k] ?? '—'),String(current[k] ?? '—')]);
  });
}
