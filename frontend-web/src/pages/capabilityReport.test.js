import { expect, it } from 'vitest';
import { differences, report } from './capabilityReport';

const row = {id:'still-capture',availability:'AVAILABLE',requiredMethods:['POST'],advertisedMethods:['POST','GET'],methodMetadataKnown:true};
const sample = {model:'G5',firmwareVersion:'1',catalogAvailable:true,capabilities:[row]};

it('drops private fields and ignores method order', () => {
  const before = report({...sample, serial:'secret',capabilities:[{...row,url:'secret'}]},'M');
  expect(JSON.stringify(before)).not.toContain('secret');
  expect(differences(before,report({...sample,capabilities:[{...row,advertisedMethods:['GET','POST']}]},'P'))).toEqual([]);
});
it('distinguishes missing operations from unknown method metadata', () => {
  const before = report(sample,'M');
  expect(differences(before,report({...sample,capabilities:[]},'P'))[0][3]).toBe('Absent');
  expect(differences(before,report({...sample,capabilities:[{...row,methodMetadataKnown:false}]},'P'))[0][1]).toBe('methodMetadataKnown');
  expect(() => report({...sample,capabilities:[row,row]},'P')).toThrow();
});
