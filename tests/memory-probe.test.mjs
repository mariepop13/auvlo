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

function peer({enabled = false, callback = false, textMode = false, task = '', card = false, selection = false, automatic = false, expanded = false, manageTasks = false, readOnlyTasks = [], taskRefs = [], resolveSelection, dispatchNative, now} = {}) {
    const sent = [], results = [], endings = [];
    const nonces = [];
    let ready = 0;
    const context = vm.createContext({
        randomUUID, utf8Size: text => Buffer.byteLength(text),
        typedReceipt(value) { results.push(value); },
        alarm() {}, cancelAlarm() {}, activate() { ready++; },
        endCall(...args) { endings.push(args[0]); },
        dispatch(id, method, params) {
            if (!dispatchNative) throw Error('Unexpected device dispatch');
            dispatchNative({id, method, params: JSON.parse(params)});
        },
        ...(now ? {Date: class extends Date { static now() { return now(); } }} : {}),
        sendMessage(message, nonce) { sent.push(JSON.parse(message)); nonces.push(nonce); },
        ...(resolveSelection ? {consumeSelectedMemory:resolveSelection, selectedMemoryResult(nonce,value) { results.push([nonce,value]); }} : {}),
        ...(callback ? {memoryProbeResult(value) { results.push(value); }} : {}),
    });
    vm.runInContext('const timing = ' + read('timing.json') + ';\n' + source, context);
    const native = (type, value, id) => vm.runInContext(
        'receiveNative(' + JSON.stringify({type, value, id}) + ').catch(finish)', context);
    const event = value => native('event', JSON.stringify(value));
    const start = (deviceControlsLocked = false) => native('start', {deviceControlsLocked, id:'fixture', task, textMode, ink:false, memoryProbe:enabled,taskCard:card,selectedMemory:selection,automaticMemory:automatic,expandedAutomaticMemory:expanded,manageTasks,readOnlyTasks,taskRefs});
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
const v2Value = JSON.stringify({schema:'auvlo.local_reference.v1',trust:'untrusted',usage:'reference_only',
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
    assert.match(p.sent[0].text,/Automatic local memory.*AUVLO_MEMORY_V2/);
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
    for (const [automatic,manageTasks,payload,expected,textMode=false] of [
        [false,true,v2Value,false], [true,false,v2Value,false], [true,true,source,true], [true,true,source,true,true],
    ]) {
        const p=peer({textMode,selection:true,automatic,expanded:true,manageTasks,taskRefs:["aaaaaaaaaaaa","bbbbbbbbbbbb","cccccccccccc","dddddddddddd"],resolveSelection:()=>payload});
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


const stamp = frame => 4000000000000 + frame;
const move = {type:'computer.move', x:{absolute:120}, y:{absolute:200}};
const click = {type:'computer.click', button:'left'};

function embeddedRecovery(textMode = false) {
    const calls = [];
    const p = peer({textMode, dispatchNative: call => calls.push(call), now: () => 5000});
    const frame = (n, window = 7) => p.native('frame', {
        frame_id:n, input_video_capture_ntp_ms:stamp(n), input_window:window, width:540, height:1212,
    });
    const batch = (batch_seq, ...actions) => p.event({
        type:'computer.commands', batch_seq, updates:actions.map(([command_id, command, n]) => ({
            op:'ready', command_id, command, input_video_capture_ntp_ms:stamp(n),
        })),
    });
    const command = (sequence, ...action) => batch(sequence, action);
    const results = () => p.sent.flatMap(event => event.results ?? []);
    const reply = async (method, success) => {
        const call = calls.shift();
        assert.equal(call?.method, method);
        await p.native('reply', success, call.id);
        return call.params;
    };
    return {p, calls, frame, batch, command, results, reply};
}

test('locked controls are distinct from expired images and never replay after unlock', async () => {
    const {p, calls, frame, batch, command, results, reply} = embeddedRecovery();
    await p.start(true);
    await p.created();
    await frame(1);
    await batch(1, ['blocked-move', move, 1], ['blocked-click', click, 1]);
    assert.deepEqual(results().map(r => r.code), ['device_controls_locked', 'device_controls_locked']);
    assert.deepEqual(calls, []);
    await p.native('interrupt', {deviceControlsLocked:false});
    assert.deepEqual(calls, []);
    await command(2, 'expired', click, 1);
    assert.equal(results().at(-1).code, 'stale_context');
    await reply('skydive_key_frame', true);
    await frame(2, 8);
    const aim = command(3, 'new-move', move, 2);
    await reply('skydive_cursor', true);
    await aim;
    const tap = command(4, 'new-click', click, 2);
    assert.equal((await reply('click', true)).input_window, 8);
    await tap;
    assert.equal(results().at(-1).status, 'succeeded');
    assert.deepEqual(calls, []);
    p.stop();
});

test('embedded stale move and click batch requests a frame at 65 observations and requires new input', async () => {
    const {p, calls, frame, batch, command, results, reply} = embeddedRecovery();
    await p.start();
    await p.created();
    for (let n = 1; n <= 64; n++) await frame(n);
    const aim = command(1, 'aim-at-64', move, 1);
    await reply('skydive_cursor', true);
    await aim;
    assert.deepEqual(results().at(-1), {command_id:'aim-at-64', status:'succeeded'});

    await frame(65);
    await batch(2, ['evicted-move', move, 1], ['evicted-click', click, 1]);
    assert.deepEqual(results().slice(-2), [
        {command_id:'evicted-move', status:'skipped', code:'stale_context'},
        {command_id:'evicted-click', status:'skipped', code:'stale_context'},
    ]);
    assert.deepEqual(calls.map(call => call.method), ['skydive_key_frame']);
    await reply('skydive_key_frame', true);
    await command(3, 'burst', click, 1);
    assert.deepEqual(results().at(-1), {command_id:'burst', status:'skipped', code:'stale_context'});
    assert.deepEqual(calls, []);

    await frame(66);
    await command(4, 'old-after-refresh', click, 1);
    assert.deepEqual(results().at(-1), {command_id:'old-after-refresh', status:'skipped', code:'stale_context'});
    assert.deepEqual(calls, []);
    const freshAim = command(5, 'fresh-aim', move, 66);
    await reply('skydive_cursor', true);
    await freshAim;
    const freshClick = command(6, 'fresh-click', click, 66);
    const actual = await reply('click', true);
    await freshClick;
    assert.deepEqual([actual.x, actual.y, actual.input_window], [120, 200, 7]);
    assert.deepEqual(results().at(-1), {command_id:'fresh-click', status:'succeeded'});
    assert.deepEqual(p.sent.map(event => event.type), Array(7).fill('computer.command.results'));
    assert.deepEqual(calls, []);
    p.stop();
});

test('embedded focus loss skips an old click even when Android cannot refresh', async () => {
    const {p, calls, frame, command, results, reply} = embeddedRecovery();
    await p.start();
    await p.created();
    await frame(1);
    const aim = command(1, 'old-focus-aim', move, 1);
    await reply('skydive_cursor', true);
    await aim;
    await p.native('interrupt');
    await command(2, 'old-focus', click, 1);
    assert.deepEqual(results().at(-1), {command_id:'old-focus', status:'skipped', code:'stale_context'});
    await reply('skydive_key_frame', false);
    assert.deepEqual(p.endings, []);
    assert.deepEqual(calls, []);

    await frame(2, 8);
    const newAim = command(3, 'new-focus-aim', move, 2);
    await reply('skydive_cursor', true);
    await newAim;
    const newClick = command(4, 'new-focus', click, 2);
    assert.equal((await reply('click', true)).input_window, 8);
    await newClick;
    assert.deepEqual(results().at(-1), {command_id:'new-focus', status:'succeeded'});

    await p.event({type:'closed', reason:'server_closed'});
    await command(5, 'after-close', click, 1);
    assert.deepEqual(calls, []);
    assert.deepEqual(p.endings, [false]);
});

test('embedded click rejected by Android asks for a new frame without replay', async () => {
    const {p, calls, frame, command, results, reply} = embeddedRecovery();
    await p.start();
    await p.created();
    await frame(1);
    const aim = command(1, 'aim', move, 1);
    await reply('skydive_cursor', true);
    await aim;

    const rejected = command(2, 'rejected', click, 1);
    await reply('click', false);
    await rejected;
    assert.deepEqual(results().at(-1), {command_id:'rejected', status:'skipped', code:'stale_context'});
    await reply('skydive_key_frame', true);
    await frame(2, 8);
    assert.deepEqual(calls, []);
    assert.equal(results().length, 2);
    p.stop();
});


test('embedded stale keyboard batch still reports skips without requesting a frame', async () => {
    const {p, calls, frame, batch, results} = embeddedRecovery();
    await p.start();
    await p.created();
    await frame(1);
    await p.native('interrupt');
    await batch(1, ['key', {type:'computer.press', key:'Return'}, 1], ['dependent-move', move, 1]);
    assert.deepEqual(results(), [
        {command_id:'key', status:'skipped', code:'stale_context'},
        {command_id:'dependent-move', status:'skipped', code:'stale_context'},
    ]);
    assert.deepEqual(calls, []);
    p.stop();
});

test('embedded stale held motion cancels the gesture without requesting a frame', async () => {
    const {p, calls, frame, command, results, reply} = embeddedRecovery();
    await p.start();
    await p.created();
    await frame(1);
    const aim = command(1, 'drag-aim', move, 1);
    await reply('skydive_cursor', true);
    await aim;
    const down = command(2, 'down', {type:'computer.drag', button:'left'}, 1);
    assert.equal((await reply('drag', true)).phase, 'down');
    await down;

    await command(3, 'missing-held-frame', move, 2);
    assert.deepEqual(results().at(-1), {command_id:'missing-held-frame', status:'skipped', code:'stale_context'});
    assert.equal((await reply('drag', true)).phase, 'cancel');
    assert.deepEqual(calls, []);
    p.stop();
});

test('typed follow-ups require a matching receipt and never activate memory', async () => {
    const p = peer({task:'Open calendar', selection:true, automatic:true, enabled:true, callback:true});
    await p.start(); await p.created();
    await p.receipt(p.sent[0]);
    assert.equal(p.ready(), 1);
    const follow = p.native('typed-followup', 'Budget < 100 $ 🎙');
    assert.equal(p.sent[1].text, 'Budget < 100 $ 🎙');
    assert.equal(p.sent[1].type, 'input.text.append');
    assert.deepEqual(p.results, []);
    await p.receipt(p.sent[1]); await follow;
    assert.deepEqual(p.results, [true]);
    await p.native('typed-followup','  ');
    await p.native('typed-followup','x'.repeat(8193));
    assert.deepEqual(p.results,[true,false,false]);
    assert.equal(p.sent.length,2);
    p.stop();
});

test('voice sessions reject typed follow-ups and mismatches never resend text', async () => {
    const v = peer(); await v.start(); await v.created();
    await v.native('typed-followup','ignored'); assert.deepEqual(v.sent,[]); v.stop();
    const p = peer({task:'Open calendar'}); await p.start(); await p.created(); await p.receipt(p.sent[0]);
    const pending = p.native('typed-followup','Next week');
    await p.receipt({...p.sent[1],event_id:'invalid'}); await pending;
    assert.deepEqual(p.results,[false]); assert.deepEqual(p.endings,[true]);
    assert.equal(p.sent.length,2);
});

test('interactive text ends each turn on stop and closes on hangup without audio', async () => {
    const p = peer({task:'First request'});
    await p.start(); await p.created(); await p.receipt(p.sent[0]);
    const command = (batch_seq, type) => p.event({type:'computer.commands',batch_seq,
        updates:[{op:'ready', command_id:'command' + batch_seq, command:{type}}]});
    await command(1,'computer.stop');
    assert.deepEqual(p.endings,[]);
    await p.event({type:'computer.commands',batch_seq:2,updates:[{op:'ready',
        command_id:'late',command:{type:'computer.click',button:'left'}}]});
    assert.equal(p.sent.at(-1).results[0].status,'skipped');
    const pending = p.native('typed-followup','Second request');
    const second = p.sent.at(-1);
    assert.equal(second.text,'Second request');
    await p.receipt(second); await pending;
    await command(3,'computer.hangup');
    assert.deepEqual(p.endings,[false]);
    assert.equal(p.sent.at(-1).type,'session.close');
    await p.native('typed-followup','Do not send');
    assert.equal(p.sent.at(-1).type,'session.close');
});

test('one typed investigation can navigate three fresh screens without another turn', async () => {
    const {p, calls, frame, command, results, reply} = embeddedRecovery(true);
    await p.start();
    await p.created();
    const follow = p.native('typed-followup', 'Compare three fictional schedules, read only.');
    const append = p.sent.at(-1);
    assert.equal(append.type, 'input.text.append');
    assertGuidedRequest(append.text, 'Compare three fictional schedules, read only.');
    await p.receipt(append);
    await follow;
    assert.deepEqual(p.results, [true]);

    const expected = [];
    for (const [index, screen] of ['schedule-list', 'weekday-schedule', 'weekend-schedule'].entries()) {
        const frameId = index + 1;
        const window = index + 7;
        await frame(frameId, window);
        const aim = command(index * 2 + 1, screen + '-move', move, frameId);
        await reply('skydive_cursor', true);
        await aim;
        const tap = command(index * 2 + 2, screen + '-click', click, frameId);
        assert.equal((await reply('click', true)).input_window, window);
        await tap;
        expected.push(
            {command_id:screen + '-move', status:'succeeded'},
            {command_id:screen + '-click', status:'succeeded'},
        );
    }

    assert.deepEqual(results(), expected);
    assert.deepEqual(calls, []);
    assert.deepEqual(p.sent.filter(event => event.type === 'input.text.append'), [append]);
    await command(7, 'investigation-complete', {type:'computer.stop'}, 3);
    assert.deepEqual(p.endings, []);
    assert.deepEqual(p.sent.filter(event => event.type === 'input.text.append'), [append]);
    await command(8, 'session-finished', {type:'computer.hangup'}, 3);
    assert.deepEqual(p.endings, [false]);
    assert.equal(p.sent.at(-1).type, 'session.close');
});

test('text can wait silently without memory and accept two turns without voice', async () => {
    const p = peer({textMode:true, enabled:true, callback:true, resolveSelection:()=>v2Value});
    await p.start(); await p.created();
    assert.equal(p.ready(),1);
    await p.native('selected-memory',v2Nonce);
    await p.native('memory-probe','Fictional checkpoint: the sample code is maple 381.');
    assert.deepEqual(p.sent,[]);
    for (const text of ['Open calendar','What app is this?']) {
        const turn = p.native('typed-followup',text);
        assertGuidedRequest(p.sent.at(-1).text, text);
        await p.receipt(p.sent.at(-1)); await turn;
    }
    assert.deepEqual(p.results,[true,true]);
    assert.equal(p.sent.length,2);
    p.stop();
});

for (const automatic of [false,true]) {
    test('reviewed text context is delivered once before typing, automatic=' + automatic, async () => {
        const p = peer({textMode:true, selection:true, automatic, resolveSelection:()=>v2Value});
        await p.start(true); await p.created();
        assert.equal(p.sent.length,0);
        const delivery = p.native('selected-memory',v2Nonce);
        assert.ok(p.sent[0].text.endsWith(v2Value));
        assert.equal(p.sent[0].text.includes('AUVLO_MEMORY_V2'),automatic);
        await p.receipt(p.sent[0]); await delivery;
        await p.native('selected-memory',v2Nonce);
        const turn = p.native('typed-followup','List the tasks');
        assert.equal(p.sent.length,2);
        assertGuidedRequest(p.sent[1].text, 'List the tasks');
        await p.receipt(p.sent[1]); await turn;
        assert.deepEqual(p.results,[[v2Nonce,true],true]);
        p.stop();
    });
}

for (const textMode of [true, false]) {
    test('only automatic sessions request investigation checkpoints, text=' + textMode, async () => {
        for (const automatic of [false, true]) {
            const p = peer({textMode, selection:true, automatic, resolveSelection:()=>v2Value});
            await p.start(true); await p.created();
            const delivery = p.native('selected-memory',v2Nonce);
            assert.equal(p.sent[0].text.includes('safe investigation'),automatic);
            assert.equal(p.sent[0].text.includes('Wait for explicit confirmation to resume earlier interrupted tasks, not for ongoing authorized observation'),automatic);
            await p.receipt(p.sent[0]); await delivery;
            await p.event({type:'closed',reason:'server_closed'});
            assert.equal(p.sent.length,1);
            p.stop();
        }
    });
}

function assertGuidedRequest(actual, request) {
    assert.match(actual, /active investigation.*plan privately.*this turn.*authorized read-only navigation/);
    assert.match(actual, /Design test scenarios.*next experiment within scope.*fictional sandbox/);
    assert.match(actual, /alternate paths.*cancel.*edge cases.*failures.*persistence.*inconsistencies/);
    assert.match(actual, /fictional scenario explicitly authorized for this app and request.*No irreversible deletion.*Never auto-publish or spend/);
    assert.match(actual, /QA summary.*untested cases and limits/);
    assert.match(actual, /progress and observations.*facts from hypotheses.*Respect memory settings/);
    assert.match(actual, /Do not ask what comes next.*Stop when done or blocked/);
    assert.match(actual, /required consent.*sensitive actions and costs/);
    assert.match(actual, /earlier interrupted work only on explicit user request/);
    assert.deepEqual(actual.split('\nUser request:\n').slice(1), [request]);
}

test('guidance preserves the entire user input and never turns blanks into requests', async () => {
    const p = peer({textMode:true});
    await p.start(); await p.created();
    await p.native('typed-followup','   ');
    await p.native('typed-followup','a'.repeat(8193));
    assert.equal(p.sent.length,0);
    const text = 'a'.repeat(8192);
    const turn = p.native('typed-followup',text);
    assert.equal(p.sent[0].text,text);
    await p.receipt(p.sent[0]); await turn;
    assert.deepEqual(p.results,[false,false,true]);
    p.stop();
});
