// node --test test/web-serial.test.cjs
const test = require('node:test');
const assert = require('node:assert/strict');
const {readFileSync} = require('node:fs');
const {join} = require('node:path');
const vm = require('node:vm');
const script = readFileSync(join(__dirname, '../app/src/main/assets/web-serial.js'), 'utf8');

function page(origin = 'https://burner.m5stack.com', top = true) {
    const env = {location: {origin}, navigator: {}, window: new EventTarget(),
        Event, EventTarget, DOMException, ReadableStream, WritableStream, atob, btoa};
    env.window.top = top ? env.window : {};
    vm.runInNewContext(script, env);
    const requests = [];
    const answers = [];
    const channel = {
        postMessage(text) {
            const message = JSON.parse(text);
            requests.push(message);
            if (message.op === 'read' && !answers.length) return;
            const value = message.op === 'read' ? answers.shift() :
                message.op === 'choose' ? {usbVendorId: 0x303a, usbProductId: 0x1001} : true;
            this.onmessage({data: JSON.stringify({id: message.id, value})});
        }
    };
    env.window.dispatchEvent(Object.assign(new Event('message'),
        {data: 'edc-serial', ports: [channel], source: null}));
    return {serial: env.navigator.serial, requests, answers, channel};
}

test('unrelated origins and subframes get no port', () => {
    assert.equal(page('https://burner.m5stack.com.example.org').serial, undefined);
    assert.equal(page(undefined, false).serial, undefined);
});

test('the selected port supports split writes, BYOB reads, close and reopen', async () => {
    const {serial, requests, answers} = page();
    assert.equal((await serial.getPorts()).length, 0);
    const port = await serial.requestPort();
    assert.equal(port.getInfo().usbVendorId, 0x303a);
    assert.equal(port.readable, null);
    await port.open({baudRate: 1500000});
    await port.setSignals({dataTerminalReady: false, requestToSend: true});
    const input = Uint8Array.from({length: 50000}, (_, i) => i & 255).subarray(1, 49999);
    const writer = port.writable.getWriter();
    await writer.write(input);
    writer.releaseLock();
    const chunks = requests.filter(r => r.op === 'write').map(r => Buffer.from(r.data, 'base64'));
    assert.ok(chunks.every(c => c.length <= 16384));
    assert.deepEqual(Buffer.concat(chunks), Buffer.from(input));
    answers.push('', btoa('\xc0\x01\x08'));
    const reader = port.readable.getReader({mode: 'byob'});
    const result = await reader.read(new Uint8Array(128));
    assert.deepEqual(Array.from(result.value), [192, 1, 8]);
    await reader.cancel();
    reader.releaseLock();
    await port.close();
    await port.open({baudRate: 115200});
    assert.equal((await serial.getPorts())[0], port);
    await port.close();
    await port.forget();
    assert.equal((await serial.getPorts()).length, 0);
});

test('disconnect ends a pending read and invalidates the previous port', async () => {
    const {serial, channel} = page();
    const port = await serial.requestPort();
    await port.open({baudRate: 115200});
    const read = port.readable.getReader().read();
    await new Promise(resolve => setImmediate(resolve));
    channel.onmessage({data: JSON.stringify({id: 0})});
    await assert.rejects(read, {name: 'NetworkError'});
    await assert.rejects(port.open({baudRate: 115200}), {name: 'NetworkError'});
    assert.equal(port.writable, null);
    assert.equal((await serial.getPorts()).length, 0);
});
