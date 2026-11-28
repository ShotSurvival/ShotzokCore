'use strict'

const path = require('path')

const modules = process.env.C8_NODE_MODULES
if (!modules) throw new Error('C8_NODE_MODULES is required')
const mineflayer = require(path.join(modules, 'mineflayer'))
const { Rcon } = require(path.join(modules, 'rcon-client'))

const host = process.env.C8_HOST || '127.0.0.1'
const port = Number(process.env.C8_PORT)
const rconPort = Number(process.env.C8_RCON_PORT)
const rconPassword = process.env.C8_RCON_PASSWORD
const lane = process.env.C8_LANE || 'unknown'
if (!Number.isInteger(port) || !Number.isInteger(rconPort) || !rconPassword) {
  throw new Error('C8_PORT, C8_RCON_PORT and C8_RCON_PASSWORD are required')
}

const delay = milliseconds => new Promise(resolve => setTimeout(resolve, milliseconds))

function waitFor(emitter, event, timeout = 30000) {
  return new Promise((resolve, reject) => {
    const timer = setTimeout(() => {
      emitter.removeListener(event, listener)
      reject(new Error(`Timed out waiting for ${event}`))
    }, timeout)
    const listener = (...args) => {
      clearTimeout(timer)
      resolve(args)
    }
    emitter.once(event, listener)
  })
}

function client(name) {
  const state = {
    messages: [],
    actionBars: [],
    packets: [],
    windows: 0,
    disconnected: false
  }
  const bot = mineflayer.createBot({
    host,
    port,
    username: name,
    auth: 'offline',
    version: '1.21.11'
  })
  bot.on('messagestr', value => state.messages.push(value))
  bot.on('actionBar', value => state.actionBars.push(value.toString()))
  bot.on('windowOpen', () => { state.windows++ })
  bot.on('end', () => { state.disconnected = true })
  bot._client.on('packet', (data, meta) => state.packets.push(meta.name))
  bot._client.on('add_resource_pack', packet => {
    bot._client.write('resource_pack_receive', { uuid: packet.uuid, result: 3 })
    bot._client.write('resource_pack_receive', { uuid: packet.uuid, result: 0 })
  })
  return { bot, state }
}

async function exercise(clientState, command, minimumEvidence = true) {
  const before = {
    messages: clientState.state.messages.length,
    actionBars: clientState.state.actionBars.length,
    packets: clientState.state.packets.length,
    windows: clientState.state.windows
  }
  clientState.bot.chat(command)
  await delay(1400)
  const evidence = {
    command,
    messages: clientState.state.messages.length - before.messages,
    actionBars: clientState.state.actionBars.length - before.actionBars,
    packets: clientState.state.packets.length - before.packets,
    windows: clientState.state.windows - before.windows
  }
  if (clientState.bot.currentWindow) {
    clientState.bot.closeWindow(clientState.bot.currentWindow)
    await delay(200)
  }
  if (minimumEvidence && evidence.messages === 0 && evidence.actionBars === 0
      && evidence.windows === 0 && evidence.packets === 0) {
    throw new Error(`No client evidence for ${command}`)
  }
  return evidence
}

async function main() {
  const rcon = await Rcon.connect({ host, port: rconPort, password: rconPassword })
  if (process.env.C8_STOP_ONLY === 'true') {
    await rcon.send('stop')
    await rcon.end()
    console.log(JSON.stringify({ lane, gracefulStopRequested: true }))
    return
  }
  const identity = lane.replace(/[^A-Za-z0-9_]/g, '').slice(0, 10)
  const alpha = client(`C8${identity}A`)
  const beta = client(`C8${identity}B`)
  const clients = [alpha, beta]
  const evidence = []
  try {
    await Promise.all(clients.map(value => waitFor(value.bot, 'spawn', 45000)))
    await rcon.send(`op ${alpha.bot.username}`)
    await rcon.send(`op ${beta.bot.username}`)
    await delay(800)

    const reloadResults = []
    if (process.env.C8_RUN_RELOADS === 'true') {
      for (const command of [
        'settings reload',
        'home reload',
        'spawn reload',
        'keyshop reload',
        'profile reload',
        'rules reload',
        'maintenance reload',
        'modpanel reload',
        'adminpanel reload',
        'guide reload',
        'ranks reload',
        'challenges reload',
        'event admin reload',
        'reports reload',
        'afkarea reload',
        'broadcast reload',
        'rtpportal reload',
        'doublejump reload',
        'tpa reload',
        'vanish reload',
        'sell reload',
        'worth reload',
        'bounty reload',
        'ah reload',
        'store reload'
      ]) {
        const response = await rcon.send(command)
        reloadResults.push({ command, responded: response.trim().length > 0 })
      }
    }

    for (const command of [
      '/settings',
      '/profile',
      '/leaderboards money',
      '/keyshop',
      '/guide',
      '/rules',
      '/ranks',
      '/home',
      '/sell',
      '/worth',
      '/ah',
      '/bounty',
      '/challenges',
      '/alt',
      '/modpanel',
      '/broadcast gui',
      '/store',
      `/tpa ${beta.bot.username}`,
      '/spawn',
      '/event'
    ]) {
      evidence.push(await exercise(alpha, command))
    }

    if (process.env.C8_FRESH_LANE === 'true') {
      evidence.push(await exercise(alpha, '/freekeys'))
    }

    if (alpha.state.disconnected || beta.state.disconnected) {
      throw new Error('A synthetic smoke client disconnected unexpectedly')
    }
    await rcon.send(`deop ${alpha.bot.username}`)
    await rcon.send(`deop ${beta.bot.username}`)
    console.log(JSON.stringify({
      lane,
      clients: clients.length,
      commands: evidence.length,
      reloadCommands: reloadResults.length,
      reloadResponses: reloadResults.filter(row => row.responded).length,
      windows: evidence.reduce((sum, row) => sum + row.windows, 0),
      responses: evidence.reduce(
        (sum, row) => sum + row.messages + row.actionBars, 0),
      dialogPackets: alpha.state.packets.filter(name => name.includes('dialog')).length,
      passed: true
    }))
  } finally {
    for (const value of clients) {
      try { value.bot.quit('C8 smoke complete') } catch {}
    }
    try { await rcon.end() } catch {}
  }
}

main().catch(error => {
  console.error(error.stack || error)
  process.exitCode = 1
})
