// 仅给当前 M5 官方顶层分享页补充 Web Serial。所有串口操作通过本页专用的 MessagePort。
(() => {
    if (window !== window.top || location.origin !== 'https://burner.m5stack.com') return false;
    let channel, sequence = 0, selected = null;
    const pending = new Map();
    const ready = new Promise(resolve => {
        function attach(event) {
            if (event.source !== null || event.data !== 'edc-serial' || event.ports.length !== 1) return;
            window.removeEventListener('message', attach);
            channel = event.ports[0];
            channel.onmessage = ({data}) => {
                const reply = JSON.parse(data);
                if (reply.id === 0) {
                    if (selected) selected.disconnected();
                    return;
                }
                const task = pending.get(reply.id);
                if (!task) return;
                pending.delete(reply.id);
                if (reply.error) task.reject(new DOMException(reply.error, reply.name || 'NetworkError'));
                else task.resolve(reply.value);
            };
            resolve();
        }
        window.addEventListener('message', attach);
    });

    async function request(op, args = {}) {
        await ready;
        const id = ++sequence;
        return new Promise((resolve, reject) => {
            pending.set(id, {resolve, reject});
            channel.postMessage(JSON.stringify({...args, id, op}));
        });
    }

    const serial = new EventTarget();
    class Port extends EventTarget {
        constructor(info) {
            super();
            this.info = info;
            this.connected = true;
            this.opened = false;
            this.reader = null;
            this.source = this.sink = null;
        }
        getInfo() { return {...this.info}; }
        check() {
            if (this !== selected || !this.connected) throw new DOMException('串口已断开', 'NetworkError');
        }
        async open(options) {
            this.check();
            if (this.opened) throw new DOMException('串口已打开', 'InvalidStateError');
            if ((options.dataBits ?? 8) !== 8 || (options.stopBits ?? 1) !== 1 ||
                    (options.parity ?? 'none') !== 'none' || (options.flowControl ?? 'none') !== 'none') {
                throw new DOMException('只支持 8N1，无流控', 'NotSupportedError');
            }
            await request('open', {baudRate: options.baudRate});
            this.opened = true;
        }
        get readable() {
            if (!this.opened) return null;
            if (!this.source) {
                const stream = new ReadableStream({
                    type: 'bytes',
                    start: controller => { this.reader = controller; },
                    pull: async controller => {
                        while (this.source === stream && this.opened) {
                            const data = await request('read');
                            if (!data) continue;
                            if (this.source === stream && this.opened) {
                                controller.enqueue(Uint8Array.from(atob(data), c => c.charCodeAt(0)));
                            }
                            return;
                        }
                    },
                    cancel: () => { if (this.source === stream) this.reader = this.source = null; }
                });
                this.source = stream;
            }
            return this.source;
        }
        get writable() {
            if (!this.opened) return null;
            if (!this.sink) {
                const stream = new WritableStream({
                    write: async chunk => {
                        const bytes = ArrayBuffer.isView(chunk)
                            ? new Uint8Array(chunk.buffer, chunk.byteOffset, chunk.byteLength) : new Uint8Array(chunk);
                        for (let i = 0; i < bytes.length; i += 16384) {
                            this.check();
                            if (this.sink !== stream) throw new DOMException('串口已关闭', 'InvalidStateError');
                            await request('write', {data: btoa(String.fromCharCode(...bytes.subarray(i, i + 16384)))});
                        }
                    },
                    close: () => { if (this.sink === stream) this.sink = null; },
                    abort: () => { if (this.sink === stream) this.sink = null; }
                });
                this.sink = stream;
            }
            return this.sink;
        }
        async setSignals(flags) {
            this.check();
            if (flags.break) throw new DOMException('不支持 BREAK', 'NotSupportedError');
            await request('setSignals', {dataTerminalReady: flags.dataTerminalReady, requestToSend: flags.requestToSend});
        }
        async getSignals() { this.check(); return request('getSignals'); }
        endStreams(disconnected) {
            this.opened = false;
            if (this.reader) {
                try {
                    if (disconnected) this.reader.error(new DOMException('串口已断开', 'NetworkError'));
                    else this.reader.close();
                } catch (_) { /* 已经关闭或出错的流。 */ }
            }
            this.reader = this.source = this.sink = null;
        }
        async close() {
            this.check();
            this.endStreams(false);
            await request('close');
        }
        async forget() {
            this.check();
            await request('forget');
            this.disconnected();
        }
        disconnected() {
            if (!this.connected) return;
            this.connected = false;
            this.endStreams(true);
            if (selected === this) selected = null;
            this.dispatchEvent(new Event('disconnect'));
            const event = new Event('disconnect');
            Object.defineProperty(event, 'target', {value: this});
            serial.dispatchEvent(event);
        }
    }
    serial.getPorts = async () => selected ? [selected] : [];
    serial.requestPort = async (options = {}) => {
        const info = await request('choose', {filters: options.filters || []});
        if (selected) selected.disconnected();
        return selected = new Port(info);
    };
    Object.defineProperty(navigator, 'serial', {value: serial, configurable: true});
    return true;
})();
