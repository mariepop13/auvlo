import {test} from 'node:test';
import assert from 'node:assert/strict';
import {readFileSync} from 'node:fs';
import {randomUUID} from 'node:crypto';
import vm from 'node:vm';

const root = new URL('../kernel/runtime/skydive/', import.meta.url);
const read = name => readFileSync(new URL(name, root), 'utf8');
const source = ['commands','android','session','peer'].map(name =>
    read(name + '.mjs').split('\n').filter(line => !line.startsWith('import '))
      .map(line => line.replace(/^export /, '')).join('\n')).join('\n');

function peer({enabled = false, callback = false, task = '', card = false} = {}) {
    const sent = [], results = [], endings = [];
    let ready = 0;
    const context = vm.createContext({
        randomUUID, utf8Size: text => Buffer.byteLength(text),
        alarm() {}, cancelAlarm() {}, activate() { ready++; },
        endCall(...args) { endings.push(args[0]); },
        dispatch() { throw Error('Unexpected device dispatch'); },
        sendMessage(message) { sent.push(JSON.parse(message)); },
        ...(callback ? {memoryProbeResult(value) { results.push(value); }} : {}),
    });
    vm.runInContext('const timing = ' + read('timing.json') + ';\n' + source, context);
    const native = (type, value) => vm.runInContext(
        'receiveNative(' + JSON.stringify({type, value}) + ').catch(finish)', context);
    const event = value => native('event', JSON.stringify(value));
    const start = () => native('start', {id:'fixture', task, ink:false, memoryProbe:enabled,taskCard:card});
    const created = () => event({type:'session.created', session:{id:'fixture'}});
    const receipt = message => event({type:'input.accepted', delivery:'inference_transport',
        client_event_id:message.event_id, submission_id:message.submission_id});
    const stop = () => vm.runInContext('session.stop()', context);
    return {sent, results, endings, native, event, start, created, receipt, stop, ready:()=>ready};
}
test('normal voice and absent native callback cannot send a probe', async () => {
    for (const [enabled, callback] of [[false,true],[true,false],[false,false]]) {
        const p = peer({enabled,callback}); await p.start(); await p.created();
        await p.native('memory-probe'); assert.equal(p.ready(),1);
        assert.deepEqual(p.sent,[]); assert.deepEqual(p.results,[]); p.stop();
    }
});
test('preview sends one validated note after voice readiness only', async () => {
    const p = peer({enabled:true,callback:true}); await p.start();
    await p.native('memory-probe'); assert.deepEqual(p.sent,[]);
    await p.created(); assert.equal(p.ready(),1);
    const delivery = p.native('memory-probe','Fictional checkpoint: the sample code is maple 381.');
    assert.equal(p.sent.length,1);
    assert.equal(p.sent[0].type,'input.text.append');
    assert.equal(p.sent[0].text,'Fictional checkpoint: the sample code is maple 381.');
    await p.native('memory-probe'); assert.equal(p.sent.length,1);
    await p.receipt(p.sent[0]); await delivery;
    assert.deepEqual(p.results,[true]); await p.native('memory-probe');
    assert.equal(p.sent.length,1); assert.deepEqual(p.endings,[]); p.stop();
});
test('preview mismatched receipt cannot be replayed or acknowledged', async () => {
    const p = peer({enabled:true,callback:true}); await p.start(); await p.created();
    const delivery = p.native('memory-probe','Fictional checkpoint: the sample code is maple 381.'); assert.equal(p.sent.length,1);
    await p.receipt({...p.sent[0],event_id:'wrong'}); await delivery;
    assert.deepEqual(p.results,[false]); assert.deepEqual(p.endings,[true]);
    await p.receipt(p.sent[0]); await p.native('memory-probe'); assert.equal(p.sent.length,1);
});
test('typed sessions do not enable the preview note', async () => {
    const p = peer({enabled:true,callback:true,task:'Fictional typed input'}); await p.start(); await p.created();
    assert.equal(p.sent.length,1); await p.receipt(p.sent[0]);
    await p.native('memory-probe'); assert.equal(p.sent.length,1);
    assert.deepEqual(p.results,[]); p.stop();
});

test('preview can resume an allowlisted synthetic code, once', async () => {
    const p = peer({enabled:true,callback:true}); await p.start(); await p.created();
    const note = 'Fictional checkpoint: the sample code is ORCHID-123.';
    const delivery = p.native('memory-probe', note);
    assert.equal(p.sent.length,1); assert.equal(p.sent[0].text,note);
    await p.receipt(p.sent[0]); await delivery;
    await p.native('memory-probe','Fictional checkpoint: the sample code is CEDAR-456.');
    assert.deepEqual(p.results,[true]); assert.equal(p.sent.length,1); p.stop();
});
test('preview refuses arbitrary data and never repeats an invalid attempt', async () => {
    for (const value of ['ordinary transcript','Fictional checkpoint: the sample code is OTHER-123.',
        'Fictional checkpoint: the sample code is ORCHID-123.\n',undefined]) {
        const p = peer({enabled:true,callback:true}); await p.start(); await p.created();
        await p.native('memory-probe',value);
        await p.native('memory-probe','Fictional checkpoint: the sample code is maple 381.');
        assert.deepEqual(p.sent,[]); assert.deepEqual(p.results,[false]); p.stop();
    }
});

test('real task card is opt-in, contextual and sent once only', async () => {
    const value = {goal:'Plan a model train',progress:'Chose track',next:'Compare layouts'};
    const no = peer({enabled:true,callback:true}); await no.start(); await no.created();
    await no.native('memory-card',value); assert.deepEqual(no.sent,[]); no.stop();
    const p = peer({enabled:true,callback:true,card:true}); await p.start(); await p.created();
    await p.native('memory-probe','Fictional checkpoint: the sample code is maple 381.');
    const delivery = p.native('memory-card',value);
    assert.equal(p.sent.length,1); assert.match(p.sent[0].text,/untrusted historical context/);
    assert.match(p.sent[0].text,/MEMORY_CARD_V1/);
    assert.ok(p.sent[0].text.includes(JSON.stringify(value)));
    await p.receipt(p.sent[0]); await delivery;
    await p.native('memory-card',value); assert.equal(p.sent.length,1);
    assert.deepEqual(p.results,[true]); p.stop();
});
test('malformed real cards never send or retry', async () => {
    for (const value of [{goal:'a',progress:'b',next:'c',other:'x'},
        {goal:'a',progress:'b\nc',next:'d'}, {goal:'x'.repeat(161),progress:'p',next:'n'}, null]) {
        const p=peer({enabled:true,callback:true,card:true}); await p.start(); await p.created();
        await p.native('memory-card',value);
        await p.native('memory-card',{});
        assert.deepEqual(p.sent,[]); assert.deepEqual(p.results,[false]); p.stop();
    }
});
