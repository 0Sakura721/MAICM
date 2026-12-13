/**
 * CI check: does the PGlite-backed `pg` actually boot the application?
 *
 * The Android build replaces node-postgres with `mobile/runtime/pg-pglite.cjs`.
 * A shim that merely type-checks is worthless 鈥?the failure mode is a server
 * that starts and then answers every request with a 500 because the schema
 * bootstrap could not run. So this runs the real server against the real shim
 * on the same machine, and fails the build if a course cannot be created and
 * read back.
 *
 * It runs the assembled payload (the artifact the APK ships), not the
 * repository, so it also proves the payload is complete: a pruned file that the
 * server needed shows up here as a module-not-found rather than as a crash on
 * someone's phone.
 *
 * Usage:  node mobile/scripts/verify-runtime.mjs [--payload <zip|dir>] [--keep]
 */
import { spawn } from 'node:child_process';
import { mkdir, mkdtemp, open, readdir, rm, stat, writeFile } from 'node:fs/promises';
import { tmpdir } from 'node:os';
import path from 'node:path';
import { fileURLToPath, pathToFileURL } from 'node:url';
import { inflateRaw } from 'node:zlib';
import { promisify } from 'node:util';

const inflateEntry = promisify(inflateRaw);

const here = path.dirname(fileURLToPath(import.meta.url));
const root = path.resolve(here, '..', '..');

/**
 * Accepts either the packed payload (`payload.zip`, which is what the APK
 * ships) or an already-unpacked payload directory. The zip is inflated into a
 * temporary directory first, so the check runs against exactly the bytes the
 * device would inflate.
 */
const payloadArg = process.argv.indexOf('--payload');
const payloadPath = path.resolve(
  payloadArg === -1 ? path.join(here, '..', 'build', 'payload.zip') : process.argv[payloadArg + 1],
);
const keepPayload = process.argv.includes('--keep');

const PORT = 7411;
const BASE = `http://127.0.0.1:${PORT}`;
const BOOT_TIMEOUT_MS = 180_000;

/**
 * Servers started in place of the first one, for cleanup to end.
 *
 * The restart check kills the original and spawns a replacement; without this the
 * replacement outlives the script. Its stdout pipe is an open handle, so Node
 * never becomes idle, and the process hangs after the last log line — in CI the
 * job was reported as cancelled rather than successful even though `PASS` had
 * printed.
 */
const spawnedForRestart = [];

function log(...args) {
  console.log('[verify-runtime]', ...args);
}

/**
 * Materialise the payload: a directory is used as-is, a zip is inflated.
 *
 * This re-implements reading a zip instead of shelling out to `unzip`, because
 * the Windows and Linux runners disagree about whether it exists 鈥?and because
 * the whole point of the check is that the archive is readable by a plain zip
 * reader, which this is.
 */
async function inflatePayload(source, destination) {
  const info = await stat(source);
  if (info.isDirectory()) return source;

  const unpacked = path.join(destination, 'payload');
  await mkdir(unpacked, { recursive: true });

  const handle = await open(source, 'r');
  try {
    // Find the end-of-central-directory record: it is the last 22 bytes plus
    // up to 65535 bytes of archive comment.
    const size = (await handle.stat()).size;
    const tailLength = Math.min(size, 22 + 0xffff);
    const tail = Buffer.allocUnsafe(tailLength);
    await handle.read(tail, 0, tailLength, size - tailLength);
    let eocd = -1;
    for (let index = tail.length - 22; index >= 0; index--) {
      if (tail.readUInt32LE(index) === 0x06054b50) {
        eocd = index;
        break;
      }
    }
    if (eocd === -1) throw new Error(`${source} is not a zip archive`);

    const entryCount = tail.readUInt16LE(eocd + 10);
    const centralOffset = tail.readUInt32LE(eocd + 16);

    // Walk the central directory to learn each entry's name, method and offset.
    const central = Buffer.allocUnsafe(size - centralOffset);
    await handle.read(central, 0, central.length, centralOffset);
    let cursor = 0;
    let files = 0;
    const buffer = Buffer.allocUnsafe(1 << 20);
    for (let index = 0; index < entryCount; index++) {
      if (central.readUInt32LE(cursor) !== 0x02014b50) {
        throw new Error(`corrupt central directory at entry ${index}`);
      }
      const method = central.readUInt16LE(cursor + 10);
      const compressedSize = central.readUInt32LE(cursor + 20);
      const nameLength = central.readUInt16LE(cursor + 28);
      const extraLength = central.readUInt16LE(cursor + 30);
      const commentLength = central.readUInt16LE(cursor + 32);
      const localOffset = central.readUInt32LE(cursor + 42);
      const name = central.toString('utf8', cursor + 46, cursor + 46 + nameLength);
      cursor += 46 + nameLength + extraLength + commentLength;

      if (name.endsWith('/')) {
        await mkdir(path.join(unpacked, name), { recursive: true });
        continue;
      }

      // The local header repeats the name and extra field, at variable length,
      // so the data offset has to be read from it rather than assumed.
      const localHeader = Buffer.allocUnsafe(30);
      await handle.read(localHeader, 0, 30, localOffset);
      const localNameLength = localHeader.readUInt16LE(26);
      const localExtraLength = localHeader.readUInt16LE(28);
      const dataOffset = localOffset + 30 + localNameLength + localExtraLength;

      const compressed = Buffer.allocUnsafe(compressedSize);
      let read = 0;
      while (read < compressedSize) {
        const { bytesRead } = await handle.read(
          compressed,
          read,
          compressedSize - read,
          dataOffset + read,
        );
        if (bytesRead === 0) break;
        read += bytesRead;
      }

      const content = method === 8 ? await inflateEntry(compressed) : compressed;
      const target = path.join(unpacked, name);
      await mkdir(path.dirname(target), { recursive: true });
      const out = await open(target, 'w');
      try {
        let written = 0;
        while (written < content.length) {
          const { bytesWritten } = await out.write(
            content,
            written,
            content.length - written,
            written,
          );
          written += bytesWritten;
        }
      } finally {
        await out.close();
      }
      files++;
    }
    log('inflated', files, 'files from', entryCount, 'entries');
  } finally {
    await handle.close();
  }
  return unpacked;
}

/** Poll the health route until the server answers or the deadline passes. */
/**
 * Wait until nothing is listening on the port.
 *
 * `SIGKILL` reaps the process, not necessarily its socket. Starting the
 * replacement while the old port is still bound gives a server that cannot
 * listen, and the health check then spends its entire timeout waiting for
 * something that will never answer — which is how this step presented in CI: not
 * a failure but a cancellation, because the job hit its own limit first.
 */
async function waitForPortToClose(deadline) {
  const net = await import('node:net');
  while (Date.now() < deadline) {
    const open = await new Promise((resolve) => {
      const socket = net.connect({ port: PORT, host: '127.0.0.1' });
      socket.setTimeout(500);
      socket.once('connect', () => {
        socket.destroy();
        resolve(true);
      });
      socket.once('error', () => resolve(false));
      socket.once('timeout', () => {
        socket.destroy();
        resolve(false);
      });
    });
    if (!open) return;
    await new Promise((resolve) => setTimeout(resolve, 250));
  }
  log('warning: the port was still open after 30s; starting the replacement anyway');
}

async function waitForHealth(deadline) {
  let lastError;
  while (Date.now() < deadline) {
    try {
      const response = await fetch(`${BASE}/api/health`, { signal: AbortSignal.timeout(5_000) });
      if (response.ok) return await response.json();
      lastError = new Error(`health responded ${response.status}`);
    } catch (error) {
      lastError = error;
    }
    await new Promise((resolve) => setTimeout(resolve, 1_000));
  }
  throw new Error(`server did not become healthy: ${lastError?.message ?? 'timeout'}`);
}

/** A cheap end-to-end write: create a course, then list it back. */
async function exercisePersistence() {
  const cookieJar = new Map();

  const call = async (pathname, init = {}) => {
    const response = await fetch(`${BASE}${pathname}`, {
      ...init,
      headers: {
        // The server mints the anonymous owner cookie on the first response;
        // reusing it is what makes the second request the same owner.
        ...(cookieJar.size > 0
          ? { cookie: [...cookieJar].map(([k, v]) => `${k}=${v}`).join('; ') }
          : {}),
        ...(init.body ? { 'content-type': 'application/json' } : {}),
        ...init.headers,
      },
      signal: AbortSignal.timeout(60_000),
    });
    for (const raw of response.headers.getSetCookie?.() ?? []) {
      const [pair] = raw.split(';');
      const index = pair.indexOf('=');
      if (index > 0) cookieJar.set(pair.slice(0, index), pair.slice(index + 1));
    }
    return response;
  };

  // Mint the owner cookie.
  const keyResponse = await call('/api/persistence/learner-key');
  if (!keyResponse.ok) throw new Error(`learner-key responded ${keyResponse.status}`);
  const { learnerKey } = await keyResponse.json();
  if (typeof learnerKey !== 'string' || learnerKey === '') {
    throw new Error('learner-key response is malformed');
  }
  log('owner resolved:', learnerKey);

  const created = await call('/api/stages', {
    method: 'POST',
    body: JSON.stringify({ name: 'verify-runtime smoke course' }),
  });
  if (!created.ok) {
    throw new Error(`stage create responded ${created.status}: ${await created.text()}`);
  }
  const { stage } = await created.json();
  if (!stage?.id) throw new Error('stage create returned no id');
  log('created stage', stage.id);

  const listed = await call('/api/stages');
  if (!listed.ok) throw new Error(`stage list responded ${listed.status}`);
  const { stages } = await listed.json();
  if (!stages?.some((entry) => entry.id === stage.id)) {
    throw new Error(
      `the created stage ${stage.id} is not in the library: ${JSON.stringify(stages)}`,
    );
  }
  log('read back', stages.length, 'stage(s) 鈥?persistence round trip works');

  // The home screen's composer creates a conversation and then opens
  // `/workspace?session=...`, which is where the run's progress and its
  // generated scenes appear. That route is gated on
  // `NEXT_PUBLIC_WORKBENCH_ENABLED`, a value inlined at build time: if the build
  // step that sets it is removed, the route redirects to `/` and the tap lands
  // back on the screen it started from — a button that appears to do nothing.
  //
  // Checked here rather than by grepping the bundle, because the flag is
  // inlined as a literal and its name does not survive compilation.
  const workspace = await call('/workspace', { redirect: 'manual' });
  const location = workspace.headers.get('location') ?? '';
  if (workspace.status >= 300 && workspace.status < 400) {
    throw new Error(
      `the workspace route redirected (${workspace.status} -> ${location}). ` +
        'NEXT_PUBLIC_WORKBENCH_ENABLED is not set on the build step, so the native ' +
        "home screen's composer would create a course and then bounce the user back",
    );
  }
  if (!workspace.ok) {
    throw new Error(`the workspace route responded ${workspace.status}`);
  }
  log('workspace route serves (workbench gate is on)');

  // The native settings screen's thinking row reads this route and writes it
  // back (mobile/.../ModelThinking.kt). It is checked here because the row is
  // built from fields this response carries, and every way they can go missing
  // looks the same on a phone: a row that says "这个模型没有可调的思考强度".
  //
  // The assertions mirror `parseModelThinking`: the slot list, the `llm` entry,
  // its `effective` and `locked` fields, and — when a model is assigned — the
  // provider's chat catalogue entry the thinking capability hangs off.
  const settings = await call('/api/model-config');
  if (settings.status === 404) {
    throw new Error(
      '/api/model-config answered 404: server persistence is off, so the model ' +
        'settings screen has nothing to read',
    );
  }
  if (!settings.ok) {
    throw new Error(`/api/model-config responded ${settings.status}`);
  }
  const view = await settings.json();
  if (!Array.isArray(view.slots) || !Array.isArray(view.providers)) {
    throw new Error('/api/model-config answered without slots/providers arrays');
  }
  if (!('revision' in view)) {
    throw new Error('/api/model-config answered without a revision to write against');
  }
  const llm = view.slots.find((entry) => entry.slot === 'llm');
  if (!llm) throw new Error('/api/model-config has no llm slot');
  if (typeof llm.locked !== 'boolean' || !llm.effective || !('status' in llm.effective)) {
    throw new Error(`the llm slot is missing locked/effective: ${JSON.stringify(llm)}`);
  }
  if (llm.effective.status === 'assigned') {
    const assigned = view.providers
      .find((provider) => provider.id === llm.effective.providerId)
      ?.capabilities?.chat?.models?.find((model) => model.id === llm.effective.modelId);
    if (!assigned) {
      throw new Error(
        `the llm slot resolves to ${llm.effective.providerId}:${llm.effective.modelId}, ` +
          'which the providers list does not offer',
      );
    }
    log(
      'model settings: llm ->',
      `${llm.effective.providerId}:${llm.effective.modelId}`,
      'thinking =',
      assigned.capabilities?.thinking?.control ?? 'none',
    );
  } else {
    // Not a failure: a fresh install has no model, and the row's job in that
    // state is to say so and point at the web screen. Asserting otherwise would
    // make CI depend on a configured model it does not have.
    log('model settings: llm unassigned (the row will ask for a model)');
  }

  // The owner cookie and the course just created, for the restart check. The
  // library is per owner: a second call that minted a fresh cookie would see an
  // empty list and fail for the wrong reason.
  return {
    cookie: [...cookieJar].map(([k, v]) => `${k}=${v}`).join('; '),
    stageIds: stages.map((entry) => entry.id),
  };
}

/**
 * Fail when the prompt templates cannot be *resolved*, not merely found.
 *
 * The payload containing templates/requirements-to-outlines/system.md is not
 * the same as the package reading it. @openmaic/generation resolves that
 * directory from import.meta.url, and Turbopack compiles the package into a
 * chunk whose virtual path makes ../.. land in the build output. Three
 * releases shipped with all 13 template directories present and generation
 * still failing, because every check asked whether the files were there.
 *
 * This asks the package itself, in the payload's own tree.
 */
async function exercisePromptTemplates(payloadDir) {
  const generationDir = path.join(payloadDir, 'node_modules', '@openmaic', 'generation');
  if (!(await stat(generationDir).catch(() => null))) {
    throw new Error('@openmaic/generation is not in the payload');
  }

  // Imported by absolute URL: the package's exports map does not publish the
  // prompts subpath, and pulling the package root would drag in the scene
  // generators and their dependencies -- provided by the Next bundle, absent
  // from a bare node process. This is the module that reads the templates.
  const loaderUrl = pathToFileURL(path.join(generationDir, 'dist', 'prompts', 'index.js')).href;

  const probe = path.join(payloadDir, '.prompt-probe.mjs');
  await writeFile(
    probe,
    [
      // The prompts subpath, not the package root: the root pulls in the scene
      // generators and their dependencies, which the Next bundle provides and a
      // bare node process does not. The subpath is what actually reads the
      // templates.
      'import { buildPrompt } from ' + JSON.stringify(loaderUrl) + ';',
      'const built = buildPrompt("requirements-to-outlines", {',
      "  requirement: 'probe',",
      "  pdfContent: 'None',",
      "  availableImages: 'None',",
      "  userProfile: 'None',",
      '  hasSourceImages: false,',
      '  imageEnabled: false,',
      '  videoEnabled: false,',
      '  mediaEnabled: false,',
      "  researchContext: 'None',",
      "  teacherContext: '',",
      '});',
      'if (!built) { console.error("UNRESOLVED"); process.exit(3); }',
      'console.log("resolved", built.system.length);',
    ].join('\n'),
  );

  try {
    const result = await new Promise((resolve, reject) => {
      const child = spawn(process.execPath, [probe], {
        cwd: payloadDir,
        env: {
          ...process.env,
          OPENMAIC_GENERATION_PROMPTS_DIR: generationDir,
        },
      });
      let out = '';
      let err = '';
      child.stdout.on('data', (chunk) => {
        out += chunk;
      });
      child.stderr.on('data', (chunk) => {
        err += chunk;
      });
      child.on('error', reject);
      child.on('close', (code) => resolve({ code, out, err }));
    });
    if (result.code !== 0) {
      throw new Error(
        'the generation package cannot resolve its prompt templates:\n' +
          `${result.err.trim() || result.out.trim()}`,
      );
    }
    log('prompt templates resolve:', result.out.trim());
  } finally {
    await rm(probe, { force: true });
  }
}

/**
 * Kill the server, start it again, and check the course is still there.
 *
 * This is the closest a CI check can get to "the user swiped the app away while
 * a course was generating". The app cannot keep a generation alive across a
 * process death — the runtime, the PGlite database and the run's execution all
 * live in that process — so what has to survive is the **record**: the course,
 * its scenes and the run's checkpoint, which is what lets the next boot resume
 * rather than start over.
 *
 * A server that came back with an empty database would look identical on a fresh
 * install and be catastrophic on a real one, and nothing else in this script
 * distinguishes those two.
 */
async function exerciseRestartSurvival(payloadDir, dataRoot, child, output, owner) {
  // The cookie from the round trip above, not a fresh one. The library is per
  // owner, so a jar of its own here would ask as a stranger and see nothing —
  // which is exactly how the first version of this check failed, with a message
  // claiming the database had been wiped.
  const call = async (pathname, init = {}) => {
    const response = await fetch(`${BASE}${pathname}`, {
      ...init,
      headers: {
        ...(owner.cookie ? { cookie: owner.cookie } : {}),
        ...(init.body ? { 'content-type': 'application/json' } : {}),
        ...init.headers,
      },
      signal: AbortSignal.timeout(30_000),
    });
    return response;
  };

  const before = await call('/api/stages');
  if (!before.ok) throw new Error(`stage list before restart responded ${before.status}`);
  const beforeStages = (await before.json()).stages ?? [];
  if (beforeStages.length === 0) {
    throw new Error(
      'the owner that created a course in the round trip cannot see it now; ' +
        `expected at least one of ${owner.stageIds.join(', ')}`,
    );
  }

  log('restarting the server to check the database survives');
  const exited = new Promise((resolve) => child.once('exit', resolve));
  child.kill('SIGKILL');
  await exited;

  // Wait for the port to actually close before starting the replacement.
  // SIGKILL ends the process but the listening socket can linger, and a second
  // server that cannot bind answers nothing — the health wait would then burn
  // its whole timeout and the job would be killed rather than report a failure.
  await waitForPortToClose(Date.now() + 30_000);

  const revived = spawn(process.execPath, [path.join(payloadDir, 'mobile', 'start.mjs')], {
    cwd: payloadDir,
    env: {
      ...process.env,
      PORT: String(PORT),
      OPENMAIC_DATA_DIR: dataRoot,
      NODE_ENV: 'production',
      COOKIE_SECURE: '0',
    },
    stdio: ['ignore', 'pipe', 'pipe'],
  });
  revived.stdout.on('data', (chunk) => {
    const text = chunk.toString();
    output.push(text);
    process.stdout.write(text);
  });
  revived.stderr.on('data', (chunk) => {
    const text = chunk.toString();
    output.push(text);
    process.stderr.write(text);
  });
  // Do not patch `child`: cleanup() closes over the original handle. The
  // replacement is registered instead, because it is the process actually
  // holding the port and the data directory, and cleanup has to end it or the
  // script never returns — its stdout pipe keeps this process alive, and in CI
  // that showed as the whole job being cancelled after PASS had already printed.
  child.removeAllListeners('exit');
  spawnedForRestart.length = 0;
  spawnedForRestart.push(revived);

  // A second boot with the payload already unpacked. The 180 s first-boot
  // timeout would let this step alone consume most of the job's budget, which is
  // what turned a stall into a cancellation instead of a failure with a message.
  await waitForHealth(Date.now() + 90_000);

  const after = await call('/api/stages');
  if (!after.ok) throw new Error(`stage list after restart responded ${after.status}`);
  const afterStages = (await after.json()).stages ?? [];
  const ids = new Set(afterStages.map((entry) => entry.id));
  const missing = beforeStages.filter((entry) => !ids.has(entry.id));
  if (missing.length > 0) {
    throw new Error(
      `the restarted server lost ${missing.length} course(s): ${missing.map((e) => e.id).join(', ')}. ` +
        'A generation interrupted by the app being closed could not resume, because its record is gone',
    );
  }

  // The run tables are what a resumed generation reads. Their absence would not
  // fail the course list above — an empty table and a missing table look the
  // same from the API — so ask for them by name.
  const probe = await call('/api/generation-runs?limit=1').catch(() => null);
  if (probe && probe.status >= 500) {
    throw new Error(`the restarted server failed a generation-run query: ${probe.status}`);
  }

  log(`restart survived: ${afterStages.length} course(s) still listed`);
}

async function main() {
  const dataRoot = await mkdtemp(path.join(tmpdir(), 'openmaic-verify-'));
  const payloadDir = await inflatePayload(payloadPath, dataRoot);
  log('payload:', payloadPath);
  log('unpacked to:', payloadDir);
  log('data dir:', dataRoot);

  const child = spawn(process.execPath, [path.join(payloadDir, 'mobile', 'start.mjs')], {
    cwd: payloadDir,
    env: {
      ...process.env,
      PORT: String(PORT),
      // The startup script honours these; setting the data dir keeps the run
      // out of the repository and out of any developer's real database.
      OPENMAIC_DATA_DIR: dataRoot,
      NODE_ENV: 'production',
      COOKIE_SECURE: '0',
    },
    stdio: ['ignore', 'pipe', 'pipe'],
  });

  const output = [];
  child.stdout.on('data', (chunk) => {
    const text = chunk.toString();
    output.push(text);
    process.stdout.write(text);
  });
  child.stderr.on('data', (chunk) => {
    const text = chunk.toString();
    output.push(text);
    process.stderr.write(text);
  });

  let exitCode;
  child.on('exit', (code) => {
    exitCode = code ?? 1;
  });

  const cleanup = async () => {
    // Every server this run started, not just the first: the restart check
    // replaces it, and the replacement is the one holding the port.
    const servers = [child, ...spawnedForRestart];
    for (const server of servers) {
      if (server.exitCode !== null || server.signalCode !== null) continue;
      server.kill('SIGKILL');
    }
    // Wait for the pipes to close rather than for a duration: an open stdout
    // stream is what keeps this process alive, so the wait has to be on the end
    // of the stream, with a cap so a wedged child cannot hang the job.
    const alive = servers.filter(
      (server) => server.exitCode === null && server.signalCode === null,
    );
    if (alive.length > 0) {
      await Promise.race([
        Promise.all(
          alive.map(
            (server) =>
              new Promise((resolve) => {
                server.once('exit', resolve);
              }),
          ),
        ),
        new Promise((resolve) => setTimeout(resolve, 10_000)),
      ]);
    }
    if (keepPayload) {
      log('keeping', dataRoot, '(pass --keep to inspect the inflated payload)');
    } else {
      await rm(dataRoot, { recursive: true, force: true });
    }
  };

  try {
    await waitForHealth(Date.now() + BOOT_TIMEOUT_MS);
    log('server is healthy');
    const owner = await exercisePersistence();
    // After the server is up: this is the check that would have caught three
    // releases of "Prompt template not found" with the files present.
    await exercisePromptTemplates(payloadDir);
    await exerciseRestartSurvival(payloadDir, dataRoot, child, output, owner);
    log('PASS');
  } catch (error) {
    console.error('[verify-runtime] FAIL:', error.message);
    if (exitCode !== undefined) console.error(`[verify-runtime] server exited with ${exitCode}`);
    console.error('[verify-runtime] last 60 lines of server output:');
    console.error(output.join('').split('\n').slice(-60).join('\n'));
    await cleanup();
    process.exitCode = 1;
    return;
  }
  await cleanup();
}

await main();
// Exit explicitly. The child processes are gone by now, but their `stdout` and
// `stderr` streams are still attached to this process and an open pipe keeps
// Node from becoming idle — the script would print PASS and then hang, which in
// CI is reported as a cancelled job rather than a passing one.
process.exit(process.exitCode ?? 0);
