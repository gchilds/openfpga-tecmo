/*
 *   __   __     __  __     __         __
 *  /\ "-.\ \   /\ \/\ \   /\ \       /\ \
 *  \ \ \-.  \  \ \ \_\ \  \ \ \____  \ \ \____
 *   \ \_\\"\_\  \ \_____\  \ \_____\  \ \_____\
 *    \/_/ \/_/   \/_____/   \/_____/   \/_____/
 *   ______     ______       __     ______     ______     ______
 *  /\  __ \   /\  == \     /\ \   /\  ___\   /\  ___\   /\__  _\
 *  \ \ \/\ \  \ \  __<    _\_\ \  \ \  __\   \ \ \____  \/_/\ \/
 *   \ \_____\  \ \_____\ /\_____\  \ \_____\  \ \_____\    \ \_\
 *    \/_____/   \/_____/ \/_____/   \/_____/   \/_____/     \/_/
 *
 * https://joshbassett.info
 * https://twitter.com/nullobject
 * https://github.com/nullobject
 *
 * Copyright (c) 2022 Josh Bassett
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with this program.  If not, see <https://www.gnu.org/licenses/>.
 */

package tecmo.snd

import arcadia.cpu.z80._
import arcadia.mem._
import arcadia.snd._
import arcadida.pocket.OptionsIO
import chisel3._
import chisel3.util._
import tecmo._

/** Represents the sound PCB. */
class Sound extends Module {
  val io = IO(new Bundle {
    /** Control port */
    val ctrl = SoundCtrlIO()
    /** Options port */
    val options = Input(OptionsIO())
    /** Sound ROM port */
    val soundRom = new SoundRomIO
    /** PCM ROM port */
    val pcmRom = new SampleRomIO
    /** Audio port */
    val audio = Output(SInt(Config.AUDIO_SAMPLE_WIDTH.W))
  })

  // Wires
  val irq = Wire(Bool())

  // Registers
  val reqReg = RegEnable(true.B, false.B, io.ctrl.req)
  val dataReg = RegEnable(io.ctrl.data, io.ctrl.req)
  val pcmGainReg = RegInit(0.U(8.W))

  // Sound CPU
  val cpu = Module(new CPU(Config.SOUND_CLOCK_DIV))
  val memMap = new MemMap(cpu.io)
  cpu.io.halt := false.B
  cpu.io.din := DontCare
  cpu.io.int := irq
  cpu.io.nmi := reqReg

  // Set interface defaults
  io.soundRom.default()

  // Sound RAM
  val soundRam = Module(new SinglePortRam(
    addrWidth = Config.SOUND_RAM_ADDR_WIDTH,
    dataWidth = Config.SOUND_RAM_DATA_WIDTH
  ))
  soundRam.io.default()

  // Scratch RAM is only used by the Silkworm (Japan) ROM set
  val scratchRam = Module(new SinglePortRam(
    addrWidth = Sound.SCRATCH_RAM_ADDR_WIDTH,
    dataWidth = Config.WORK_RAM_DATA_WIDTH
  ))
  scratchRam.io.default()

  // FM
  // A/B: swap Jotego JTOPL for MiSTer OPL2 implementation.
  // val fm = Module(new JTOPL(Config.CPU_CLOCK_FREQ, Sound.FM_SAMPLE_CLOCK_FREQ))
  val fm = Module(new OPL2MiSTer(Config.CPU_CLOCK_FREQ))
  irq := fm.io.irq
  fm.io.cpu.default()

  // PCM
  val pcm = Module(new JT5205(Config.CPU_CLOCK_FREQ, Sound.PCM_SAMPLE_CLOCK_FREQ))

  // PCM counter
  val pcmCounter = Module(new PCMCounter)
  pcmCounter.io.cen := pcm.io.vclk
  pcmCounter.io.wr := false.B
  pcmCounter.io.high := DontCare
  pcm.io.din := pcmCounter.io.dout
  pcmCounter.io.din := cpu.io.dout
  pcmCounter.io.rom <> io.pcmRom

  /**
   * Sets the PCM address register.
   *
   * @param high The high address flag.
   */
  def setAddr(high: Boolean): Unit = {
    pcmCounter.io.wr := true.B
    pcmCounter.io.high := high.B
  }

  /**
   * Sets the PCM gain register.
   *
   * @param value The gain value.
   */
  def setGain(value: Bits): Unit = {
    pcmGainReg := value.asUInt
  }

  when(io.options.gameIndex === Game.RYGAR.U) {
    memMap(0x0000 to 0x3fff).readMem(io.soundRom)
    memMap(0x4000 to 0x47ff).readWriteMem(soundRam.io)
    memMap(0x8000 to 0x8001).readWriteMem(fm.io.cpu)
    memMap(0xc000).r { (_, _) => dataReg }
    memMap(0xc000).w { (_, _, _) => setAddr(false) }
    memMap(0xd000).w { (_, _, _) => setAddr(true) }
    memMap(0xe000).w { (_, _, data) => setGain(data) }
    memMap(0xf000).w { (_, _, _) => reqReg := false.B }
  }

  when(io.options.gameIndex === Game.GEMINI.U || io.options.gameIndex === Game.SILKWORM.U) {
    memMap(0x0000 to 0x7fff).readMem(io.soundRom)
    memMap(0x2000 to 0x207f).readWriteMem(scratchRam.io)
    memMap(0x8000 to 0x87ff).readWriteMem(soundRam.io)
    memMap(0xa000 to 0xa001).readWriteMem(fm.io.cpu)
    memMap(0xc000).r { (_, _) => dataReg }
    memMap(0xc000).w { (_, _, _) => setAddr(false) }
    memMap(0xc400).w { (_, _, _) => setAddr(true) }
    memMap(0xc800).w { (_, _, data) => setGain(data) }
    memMap(0xcc00).w { (_, _, _) => reqReg := false.B }
  }

  // Chip outputs (sample-and-hold at each chip's internal sample strobe)
  val fmHold = RegEnable(fm.io.audio.bits, 0.S(16.W), io.options.fm && fm.io.audio.valid)
  val pcmHold = RegEnable(pcm.io.audio.bits, 0.S(12.W), io.options.pcm && pcm.io.audio.valid)

  // Resample FM to Pocket I2S 48kHz using an event-driven box filter.
  //
  // OPL2-style FM cores often generate samples at ~55kHz (not 48kHz). If we simply hold those
  // and feed a 48kHz output chain, high notes can develop audible imaging/beat ("rattle").
  //
  // Approach: in each 48kHz output window (250 cycles at 12MHz), average all FM samples that
  // arrived (based on `fm.io.audio.valid`). This provides a basic anti-alias filter during
  // the rate conversion from ~55kHz -> 48kHz.
  val OUT_HZ = 48_000
  val OUT_DIV = (Config.CPU_CLOCK_FREQ / OUT_HZ).toInt // 250 @ 12MHz
  require(OUT_DIV > 0, "OUT_DIV must be positive")

  val outPhaseReg = RegInit(0.U(8.W))
  val fmAccReg = RegInit(0.S((16 + 2).W)) // enough for summing ~2 samples/window
  val fmCountReg = RegInit(0.U(2.W))      // 0..3 is plenty
  val fm48kReg = RegInit(0.S(16.W))

  val fmPrevValid = RegNext(fm.io.audio.valid, false.B)
  val fmRising = fm.io.audio.valid && !fmPrevValid

  when(io.options.fm && fmRising) {
    fmAccReg := fmAccReg + fm.io.audio.bits
    when(fmCountReg =/= 3.U) { fmCountReg := fmCountReg + 1.U }
  }

  val outTick = outPhaseReg === (OUT_DIV - 1).U
  when(outTick) {
    val avg = Wire(SInt(16.W))
    avg := fm48kReg
    when(fmCountReg === 1.U) {
      avg := fmAccReg.asSInt
    }.elsewhen(fmCountReg === 2.U) {
      avg := (fmAccReg >> 1).asSInt
    }
    fm48kReg := avg
    fmAccReg := 0.S
    fmCountReg := 0.U
    outPhaseReg := 0.U
  }.otherwise {
    outPhaseReg := outPhaseReg + 1.U
  }

  // Mix at the final output rate.
  val mixed48k = AudioMixer.sum(Config.AUDIO_SAMPLE_WIDTH,
    fm48kReg -> 1,
    pcmHold -> 0.5
  )

  // Hold output stable (48k update) for the downstream I2S.
  val outReg = RegEnable(mixed48k, 0.S(16.W), outTick)
  io.audio := outReg
}

object Sound {
  /** The FM sample clock frequency (Hz) */
  val FM_SAMPLE_CLOCK_FREQ = 4_000_000
  /** The PCM sample clock frequency (Hz) */
  val PCM_SAMPLE_CLOCK_FREQ = 400_000
  /** The width of the scratch RAM address bus */
  val SCRATCH_RAM_ADDR_WIDTH = 7
}
