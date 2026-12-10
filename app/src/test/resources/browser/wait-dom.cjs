const {readFileSync} = require('node:fs');
const {runInNewContext} = require('node:vm');
const nodes = process.argv[1].split(',').filter(Boolean).map(flag => ({
  style: {display: flag === 'true' ? 'block' : 'none', visibility: 'visible', opacity: '1'},
  getBoundingClientRect() { return {width: 60, height: 20}; }
}));
const document = {
  body: {innerText: nodes.some(n => n.style.display === 'block') ? 'Job finished' : ''},
  querySelector: () => nodes[0] || null,
  querySelectorAll: () => nodes,
  readyState: 'complete'
};
console.log(runInNewContext(readFileSync(0, 'utf8'), {document, window: {}, getComputedStyle: n => n.style}));
