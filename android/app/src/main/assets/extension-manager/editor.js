import {createScriptEditor as createEditor} from './vendor/editor/bundle.js';

// Repository packages retain their signature and can only be edited upstream.
export function createScriptEditor(host, options) {
 const editor = createEditor(host, options);
 let key;
 return {
  ...editor,
  open(model) {
   key = model.key;
   editor.open({...model, readOnly: model.readOnly || window.androidManager.readOnly(key)});
  },
  setReadOnly(value) { editor.setReadOnly(value || window.androidManager.readOnly(key)); }
 };
}
