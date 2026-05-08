package arcadia.snd

import arcadia.clk.ClockDivider
import arcadia.mem._
import chisel3._
import chisel3.experimental._
import chisel3.util._

/**
 * MiSTer Tecmo's OPL2 (YM3812) implementation.
 *
 * This is an A/B diagnostic drop-in for the FM path to compare against `JTOPL`.
 *
 * Notes:
 * - MiSTer `opl2` runs an internal sample enable around ~55kHz. It does not expose a strobe.
 * - We generate `audio.valid` at ~55kHz using a divider, and treat `audio.bits` as stable at that cadence.
 */
class OPL2MiSTer(clockFreqHz: Double) extends Module {
  val io = IO(new Bundle {
    /** CPU port */
    val cpu = Flipped(MemIO(1, 8))
    /** IRQ */
    val irq = Output(Bool())
    /** Audio output port */
    val audio = ValidIO(SInt(16.W))
  })

  // MiSTer defines SAMPLE_CLK_FREQ as 0.055 MHz (55 kHz).
  private val sampleHz = 55_000.0

  class OPL2_ extends BlackBox(
    Map(
      // MiSTer expects CLK_FREQ in MHz (real).
      "CLK_FREQ" -> DoubleParam(clockFreqHz / 1_000_000.0)
    )
  ) with HasBlackBoxPath {
    val io = IO(new Bundle {
      val rst = Input(Bool())
      val clk = Input(Bool())

      val din = Input(Bits(8.W))
      val dout = Output(Bits(8.W))

      val cs_n = Input(Bool())
      val wr_n = Input(Bool())
      val a0 = Input(Bool())

      val irq_n = Output(Bool())
      val sample = Output(SInt(16.W))
    })

    override def desiredName = "opl2"

    // RTL sources (vendored from MiSTer) for simulation + FPGA build.
    // Includes `opl.vh` which is referenced by `opl2.v`.
    addPath("quartus/opl2_mister/opl.vh")
    addPath("quartus/opl2_mister/opl2.v")
    addPath("quartus/opl2_mister/opl_edge_detector.v")
    addPath("quartus/opl2_mister/opl_log_sine_lut.v")
    addPath("quartus/opl2_mister/opl_exp_lut.v")
    addPath("quartus/opl2_mister/env_rate_counter.v")
    addPath("quartus/opl2_mister/envelope_generator.v")
    addPath("quartus/opl2_mister/ksl_add_rom.v")
    addPath("quartus/opl2_mister/operator.v")
    addPath("quartus/opl2_mister/phase_generator.v")
    addPath("quartus/opl2_mister/timer.v")
    addPath("quartus/opl2_mister/tremolo.v")
    addPath("quartus/opl2_mister/vibrato.v")
    addPath("quartus/opl2_mister/calc_phase_inc.v")
    addPath("quartus/opl2_mister/calc_rhythm_phase.v")
  }

  val m = Module(new OPL2_)
  m.io.rst := reset.asBool
  m.io.clk := clock.asBool

  m.io.cs_n := false.B
  m.io.wr_n := !io.cpu.wr
  m.io.a0 := io.cpu.addr(0)
  m.io.din := io.cpu.din

  io.cpu.dout := m.io.dout
  io.irq := !m.io.irq_n

  // Generate a ~55kHz strobe so the rest of the audio pipeline can sample at a reasonable cadence.
  io.audio.valid := ClockDivider(clockFreqHz / sampleHz)
  io.audio.bits := m.io.sample
}

