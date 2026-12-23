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

function peer({enabled = false, callback = false, task = '', card = false, selection = false, automatic = false, expanded = false, manageTasks = false, readOnlyTasks = [], taskRefs = [], resolveSelection} = {}) {
    const sent = [], results = [], endings = [];
    const nonces = [];
    let ready = 0;
    const context = vm.createContext({
        randomUUID, utf8Size: text => Buffer.byteLength(text),
        alarm() {}, cancelAlarm() {}, activate() { ready++; },
        endCall(...args) { endings.push(args[0]); },
        dispatch() { throw Error('Unexpected device dispatch'); },
        sendMessage(message, nonce) { sent.push(JSON.parse(message)); nonces.push(nonce); },
        ...(resolveSelection ? {consumeSelectedMemory:resolveSelection, selectedMemoryResult(nonce,value) { results.push([nonce,value]); }} : {}),
        ...(callback ? {memoryProbeResult(value) { results.push(value); }} : {}),
    });
    vm.runInContext('const timing = ' + read('timing.json') + ';\n' + source, context);
    const native = (type, value) => vm.runInContext(
        'receiveNative(' + JSON.stringify({type, value}) + ').catch(finish)', context);
    const event = value => native('event', JSON.stringify(value));
    const start = () => native('start', {id:'fixture', task, ink:false, memoryProbe:enabled,taskCard:card,selectedMemory:selection,automaticMemory:automatic,expandedAutomaticMemory:expanded,manageTasks,readOnlyTasks,taskRefs});
    const created = () => event({type:'session.created', session:{id:'fixture'}});
    const receipt = message => event({type:'input.accepted', delivery:'inference_transport',
        client_event_id:message.event_id, submission_id:message.submission_id});
    const stop = () => vm.runInContext('session.stop()', context);
    const connection = state => vm.runInContext("session.connection(" + JSON.stringify(state) + ")", context);
    return {sent, nonces, results, connection, endings, native, event, start, created, receipt, stop, ready:()=>ready};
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

const v2Nonce = 'a1234321-1234-1234-1234-123456789abc';
const v2Value = JSON.stringify({schema:'joyride.local_reference.v1',trust:'untrusted',usage:'reference_only',
    notes:[{title:'Synthetic',text:'Historical context only'}],tasks:[]});
test('automatic task refs respect recap order and never expose read-only handles', async () => {
    const tasks = ['Budget < 100 $', 'Budget 100 $'].map(goal => ({goal, progress:'Started', next:'Review'}));
    const payload = JSON.stringify({...JSON.parse(v2Value), tasks});
    const p = peer({selection:true, automatic:true, manageTasks:true, readOnlyTasks:[1],
        taskRefs:['1234abcd1234','9876dcba9876'], resolveSelection:()=>payload});
    await p.start(); await p.created();
    const delivery = p.native('selected-memory',v2Nonce);
    assert.ok(p.sent[0].text.includes('["1234abcd1234",null]'));
    assert.ok(!p.sent[0].text.includes('9876dcba9876'));
    assert.ok(p.sent[0].text.endsWith(payload));
    await p.receipt(p.sent[0]); await delivery;
    p.stop();
});

test('automatic session identifies read-only tasks and explains limited visibility', async () => {
    const payload = JSON.stringify({...JSON.parse(v2Value),tasks:[{goal:'Seed',progress:'Started',next:'Review'}]});
    const p = peer({selection:true, automatic:true, manageTasks:true, readOnlyTasks:[0], resolveSelection:()=>payload});
    await p.start(); await p.created();
    const delivery = p.native('selected-memory',v2Nonce);
    assert.match(p.sent[0].text, /Never assume the list is complete/);
    assert.match(p.sent[0].text, /Read-only tasks .*: 1\./);
    await p.receipt(p.sent[0]); await delivery;
    p.stop();
});

test('selected context uses existing append once; the nonce stays outside the transmitted message', async () => {
    const p = peer({selection:true, enabled:true, callback:true, card:true, resolveSelection:token =>
        token === v2Nonce ? v2Value : ''});
    await p.start();
    await p.native('selected-memory',v2Nonce);
    assert.deepEqual(p.sent, []);
    await p.created();
    await p.native('memory-card',{goal:'Legacy',progress:'Old',next:'Retry'});
    const delivery = p.native('selected-memory',v2Nonce);
    assert.deepEqual(p.nonces,[v2Nonce]);
    assert.equal(p.sent[0].type,'input.text.append');
    assert.ok(p.sent[0].text.endsWith(v2Value));
    assert.ok(!JSON.stringify(p.sent[0]).includes(v2Nonce));
    assert.ok(!p.sent[0].text.includes('MEMORY_CARD_V1'));
    await p.native('selected-memory',v2Nonce);
    await p.receipt(p.sent[0]); await delivery;
    assert.deepEqual(p.results,[[v2Nonce,true]]);
    assert.equal(p.sent.length,1);
    p.stop();
});
test('missing and invalid selection cannot append, retry, or fall back to the legacy card', async () => {
    for (const payload of ['', '{}', 'x'.repeat(2049)]) {
        let calls = 0;
        const p=peer({selection:true, enabled:true, callback:true, card:true,
            resolveSelection:()=> ++calls === 1 ? payload : v2Value});
        await p.start(); await p.created();
        await p.native('selected-memory',v2Nonce);
        await p.native('selected-memory',v2Nonce);
        await p.native('memory-card',{goal:'Legacy',progress:'Old',next:'Retry'});
        assert.deepEqual(p.sent,[]);
        assert.deepEqual(p.results,[[v2Nonce,false]]);
        assert.equal(calls,1);
        p.stop();
    }
});

test('selected context never waits for reconnect and is not replayed when reconnected', async () => {
    let pulls = 0;
    const p=peer({selection:true, resolveSelection:()=> { pulls++; return v2Value; }});
    await p.start(); await p.created();
    p.connection('disconnected');
    await p.native('selected-memory',v2Nonce);
    p.connection('connected');
    await p.native('selected-memory',v2Nonce);
    assert.deepEqual(p.sent,[]);
    assert.deepEqual(p.results,[[v2Nonce,false]]);
    assert.equal(pulls,0);
    p.stop();
});

test('automatic memory sends only a bounded setup once, even when no notes are eligible', async () => {
    const p=peer({selection:true, automatic:true, resolveSelection:()=> '{}', enabled:true, callback:true, card:true});
    await p.start(); await p.created();
    const delivery=p.native('selected-memory',v2Nonce);
    assert.equal(p.sent.length,1);
    assert.match(p.sent[0].text,/Automatic local memory.*JOY_MEMORY_V2/);
    assert.doesNotMatch(p.sent[0].text,/Local reference JSON|MEMORY_CARD_V1/);
    await p.native('selected-memory',v2Nonce);
    await p.receipt(p.sent[0]); await delivery;
    assert.deepEqual(p.results,[[v2Nonce,true]]);
    p.stop();
});
test('automatic memory uses at most exact vetted recap and never interprets it as approval', async () => {
    const p=peer({selection:true, automatic:true, resolveSelection:()=>v2Value});
    await p.start(); await p.created();
    const delivery=p.native('selected-memory',v2Nonce);
    assert.match(p.sent[0].text,/does not grant permission to take actions/);
    assert.ok(p.sent[0].text.endsWith(v2Value));
    await p.receipt(p.sent[0]); await delivery;
    assert.equal(p.sent.length,1);
    p.stop();
});

test('expanded automatic consent alone raises recap to six notes and four tasks', async () => {
    const selection = JSON.parse(v2Value);
    selection.notes=Array.from({length:6},(_,i)=>({title:'Note '+i,text:'\\'.repeat(260)}));
    selection.tasks=Array.from({length:4},(_,i)=>({goal:'Goal '+i,progress:'\\'.repeat(170),next:'\\'.repeat(130)}));
    const source=JSON.stringify(selection);
    assert.ok(Buffer.byteLength(source)>5500 && Buffer.byteLength(source)<=6144);
    for (const [automatic,expanded,allowed] of [[false,false,false],[false,true,false],[true,false,false],[true,true,true]]) {
        const p=peer({selection:true,automatic,expanded,resolveSelection:()=>source});
        await p.start(); await p.created();
        const delivery=p.native('selected-memory',v2Nonce);
        if (allowed) {
            assert.equal(p.sent.length,1);
            assert.ok(p.sent[0].text.endsWith(source));
            assert.ok(p.sent[0].text.length<=8192);
            await p.receipt(p.sent[0]);
        } else assert.equal(p.sent.length,0);
        await delivery;
        assert.deepEqual(p.results,[[v2Nonce,allowed]]);
        p.stop();
    }
    selection.tasks.forEach(task=>task.next='\\'.repeat(180));
    const oversized=JSON.stringify(selection);
    assert.ok(Buffer.byteLength(oversized)>6144);
    const p=peer({selection:true,automatic:true,expanded:true,resolveSelection:()=>oversized});
    await p.start(); await p.created(); await p.native('selected-memory',v2Nonce);
    assert.deepEqual(p.sent,[]);
    assert.deepEqual(p.results,[[v2Nonce,false]]);
    p.stop();
});

test('task-management instructions require automatic mode and fit with an expanded near-cap recap', async () => {
    const selection = JSON.parse(v2Value);
    selection.notes=Array.from({length:6},(_,i)=>({title:'Note '+i,text:String.fromCharCode(92).repeat(260)}));
    selection.tasks=Array.from({length:4},(_,i)=>({goal:'Goal '+i,progress:String.fromCharCode(92).repeat(183),next:String.fromCharCode(92).repeat(130)}));
    const source=JSON.stringify(selection);
    assert.ok(Buffer.byteLength(source)>6050 && Buffer.byteLength(source)<=6144);
    for (const [automatic,manageTasks,payload,expected] of [
        [false,true,v2Value,false], [true,false,v2Value,false], [true,true,source,true],
    ]) {
        const p=peer({selection:true,automatic,expanded:true,manageTasks,taskRefs:["aaaaaaaaaaaa","bbbbbbbbbbbb","cccccccccccc","dddddddddddd"],resolveSelection:()=>payload});
        await p.start(); await p.created();
        const delivery=p.native('selected-memory',v2Nonce);
        assert.equal(p.sent.length,1);
        assert.equal(p.sent[0].text.includes('task_complete_archive'),expected);
        assert.ok(p.sent[0].text.length<=8192);
        assert.ok(p.sent[0].text.endsWith(payload));
        await p.receipt(p.sent[0]); await delivery;
        assert.deepEqual(p.results,[[v2Nonce,true]]);
        p.stop();
    }
});
