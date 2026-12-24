// Opens the browser named by BROWSER: chromium (the default), firefox or webkit. PLAYWRIGHT names the playwright module's folder, CHROMIUM a
// Chromium to use instead of playwright's own. None of them may be heard: somebody may be sitting at the machine that runs this.
import { createRequire } from 'node:module';
const playwright = createRequire(import.meta.url)(process.env.PLAYWRIGHT ?? 'playwright');
export const engine = process.env.BROWSER || 'chromium';
const own = {
  chromium: { executablePath: process.env.CHROMIUM, args: ['--autoplay-policy=no-user-gesture-required', '--mute-audio'] },
  firefox: { firefoxUserPrefs: { 'media.volume_scale': '0.0' } },
  webkit: { env: { ...process.env, PULSE_SERVER: '/dev/null', PIPEWIRE_REMOTE: 'none', ALSA_CONFIG_PATH: '/dev/null', GST_PLUGIN_FEATURE_RANK: 'fakeaudiosink:MAX' } },
};
export const launch = (profile, options = {}) => playwright[engine].launchPersistentContext(profile, { headless: !process.env.HEADED, ...options, ...own[engine] });
/** With TURN_PROXY_PORT the viewer reaches a local test relay through tools/shape.py on that port. The device's own leg is left as it is. */
export const shaped = page => process.env.TURN_PROXY_PORT && page.addInitScript(port => {
  const Native = window.RTCPeerConnection;
  window.RTCPeerConnection = class extends Native {
    setConfiguration(config) {
      for (const server of config.iceServers) server.urls = server.urls.map(url => url.replace(/^(turn:[^:]+:)\d+(?=\?transport=udp$)/, (_, prefix) => prefix + port));
      super.setConfiguration(config);
    }
  };
}, Number(process.env.TURN_PROXY_PORT));
