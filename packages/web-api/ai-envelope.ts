import type { AiSettingsChallenge } from './ai-settings'

type Bytes = { getBytes(): string }
type Forge<Integer, Digest, Buffer> = {
  jsbn: { BigInteger: new (value: string, radix: number) => Integer }
  pki: {
    setRsaPublicKey(modulus: Integer, exponent: Integer): {
      encrypt(value: string, mode: 'RSA-OAEP', options: {
        md: Digest
        mgf1: { md: Digest }
        seed: string
      }): string
    }
  }
  md: { sha256: { create(): Digest } }
  cipher: {
    createCipher(algorithm: 'AES-GCM', key: string): {
      start(options: { iv: string; additionalData: string; tagLength: number }): void
      update(value: Buffer): void
      finish(): boolean
      output: Bytes
      mode: { tag: Bytes }
    }
  }
  util: { bytesToHex(bytes: string): string; createBuffer(bytes: string): Buffer }
}

function binary(bytes: Uint8Array) {
  return String.fromCharCode(...bytes)
}

function base64Url(bytes: string) {
  return btoa(bytes).replaceAll('+', '-').replaceAll('/', '_').replace(/=+$/, '')
}

export function sealAiSettings<Integer, Digest, Buffer>(
  forge: Forge<Integer, Digest, Buffer>, challenge: AiSettingsChallenge, data: object,
) {
  const {kid, n, e} = challenge
  if (typeof kid !== 'string' || !/^[A-Za-z0-9_-]{1,128}$/.test(kid) ||
    typeof n !== 'string' || !/^[A-Za-z0-9_-]{342}$/.test(n) || e !== 'AQAB') {
    throw new Error('AI 密钥传输公钥无效')
  }
  const modulus = atob(n.replaceAll('-', '+').replaceAll('_', '/') + '==')
  if (modulus.length !== 256 || modulus.charCodeAt(0) < 128 || base64Url(modulus) !== n) {
    throw new Error('AI 密钥传输公钥无效')
  }
  const payload = new TextEncoder().encode(JSON.stringify(data))
  if (!payload.length || payload.length > 8192) throw new Error('AI 设置超过传输长度限制')
  const random = new Uint8Array(76)
  try {
    crypto.getRandomValues(random)
    const publicKey = forge.pki.setRsaPublicKey(new forge.jsbn.BigInteger(forge.util.bytesToHex(modulus), 16),
      new forge.jsbn.BigInteger('10001', 16))
    const header = base64Url(JSON.stringify({alg:'RSA-OAEP-256', enc:'A256GCM', kid}))
    const key = binary(random.subarray(0, 32))
    const iv = binary(random.subarray(32, 44))
    const wrapped = publicKey.encrypt(key, 'RSA-OAEP', {
      md: forge.md.sha256.create(),
      mgf1: {md: forge.md.sha256.create()},
      seed: binary(random.subarray(44)),
    })
    const cipher = forge.cipher.createCipher('AES-GCM', key)
    cipher.start({iv, additionalData:header, tagLength:128})
    cipher.update(forge.util.createBuffer(binary(payload)))
    if (!cipher.finish()) throw new Error('无法加密 AI 设置')
    return [header, ...[wrapped, iv, cipher.output.getBytes(), cipher.mode.tag.getBytes()].map(base64Url)].join('.')
  } finally {
    payload.fill(0)
    random.fill(0)
  }
}
