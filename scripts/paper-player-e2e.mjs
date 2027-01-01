import mineflayer from 'mineflayer';

const host = process.env.E2E_HOST || '127.0.0.1';
const port = Number(process.env.E2E_PORT || 25565);
const username = process.env.E2E_USERNAME || 'E2EBot';
const expectedKit = new Map([
  ['stone_sword', 1],
  ['stone_pickaxe', 1],
  ['stone_axe', 1],
  ['stone_shovel', 1],
  ['bread', 16],
  ['oak_log', 8],
]);

let bot;
let poll;
let finished = false;
let spawned = false;
let commandSent = false;
const messages = [];

function snapshot() {
  if (!bot?.inventory) return [];
  return bot.inventory.items().map((item) => ({ name: item.name, count: item.count }));
}

function finish(code, message) {
  if (finished) return;
  finished = true;
  clearTimeout(timeout);
  if (poll) clearInterval(poll);
  if (message) {
    if (code === 0) console.log(message);
    else console.error(message);
  }
  if (code !== 0) console.error('Inventory:', JSON.stringify(snapshot()));
  if (messages.length > 0) console.error('Messages:', JSON.stringify(messages));
  try {
    bot?.quit();
  } catch {
    // The connection may already be closed after a kick or protocol error.
  }
  setTimeout(() => process.exit(code), 300);
}

function fail(error) {
  finish(1, error instanceof Error ? error.message : String(error));
}

const timeout = setTimeout(() => {
  fail(new Error('Timed out waiting for player spawn, starter kit, or command response'));
}, 90_000);

bot = mineflayer.createBot({
  host,
  port,
  username,
  auth: 'offline',
  version: '26.1', // Paper 26.2 is reached through the installed Via plugins.
});

bot.on('spawn', () => {
  if (spawned || finished) return;
  spawned = true;
  console.log(`Player ${username} joined ${host}:${port}`);
  poll = setInterval(checkInventory, 250);
  checkInventory();
});

bot.on('messagestr', (message) => {
  messages.push(message);
  if (!commandSent) return;
  if (/unknown or incomplete command|no permission/i.test(message)) {
    fail(new Error(`Player command was rejected: ${message}`));
    return;
  }
  if (message.includes('Version') && message.includes('1.0.0')) {
    finish(0, `Player inventory and command E2E passed: ${message}`);
  }
});

bot.on('kicked', (reason) => {
  fail(new Error(`Player was kicked: ${JSON.stringify(reason)}`));
});
bot.on('error', fail);
bot.on('end', () => {
  if (!finished) fail(new Error('Connection ended before the player E2E completed'));
});

function checkInventory() {
  if (finished || commandSent) return;
  const counts = new Map();
  for (const item of snapshot()) {
    counts.set(item.name, (counts.get(item.name) || 0) + item.count);
  }
  const complete = [...expectedKit].every(([name, amount]) => counts.get(name) === amount);
  if (!complete) return;
  commandSent = true;
  if (poll) clearInterval(poll);
  console.log('Starter kit inventory verified:', JSON.stringify(snapshot()));
  bot.chat('/samplese version');
}
