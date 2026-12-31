import {afterEach,describe,expect,it,vi} from 'vitest'
import {createHash,webcrypto} from 'node:crypto'
import {sha256Hex} from '../../src/sha256'
import {progressImageFingerprint} from '../../src/progress-image-upload'

afterEach(()=>vi.unstubAllGlobals())

describe('SHA-256 on secure and non-secure origins',()=>{
  it('matches known SHA-256 vectors when Web Crypto is unavailable',async()=>{
    vi.stubGlobal('crypto',{})
    expect(await sha256Hex(new Uint8Array())).toBe('e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855')
    expect(await sha256Hex(new TextEncoder().encode('abc'))).toBe('ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad')
  })
  it('matches native SHA-256 for varied binary lengths including the 10 MB upload limit',async()=>{
    vi.stubGlobal('crypto',{})
    for(const length of [1,55,56,63,64,65,1024,10*1024*1024]){
      const bytes=Uint8Array.from({length},(_,i)=>(i*31+17)&255)
      const expected=createHash('sha256').update(bytes).digest('hex')
      expect(await sha256Hex(bytes.buffer)).toBe(expected)
    }
  })
  it('keeps the same file fingerprint across secure and LAN HTTP contexts',async()=>{
    const bytes=new TextEncoder().encode('same upload')
    const file={name:'a.png',type:'image/png',size:bytes.length,arrayBuffer:async()=>bytes.buffer}
    vi.stubGlobal('crypto',webcrypto)
    const secure=await progressImageFingerprint(file)
    vi.stubGlobal('crypto',{})
    expect(await progressImageFingerprint(file)).toBe(secure)
  })
})
