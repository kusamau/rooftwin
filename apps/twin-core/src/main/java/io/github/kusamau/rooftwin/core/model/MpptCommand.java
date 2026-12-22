package io.github.kusamau.rooftwin.core.model;

import com.fasterxml.jackson.annotation.JsonIgnore;
import io.github.kusamau.rooftwin.core.MpptSpec;

/** Commands declared by {@code dtmi:io:github:kusamau:rooftwin:MpptChargeController;1}. */
public sealed interface MpptCommand extends Command
    permits MpptCommand.ResetDailyCounters, MpptCommand.SetMaxChargeCurrent {

  @Override
  @JsonIgnore
  default String interfaceDtmi() {
    return Dtmi.MPPT_CHARGE_CONTROLLER;
  }

  /** DTDL {@code resetDailyCounters}: no request, no response. */
  record ResetDailyCounters() implements MpptCommand {
    @Override
    @JsonIgnore
    public String name() {
      return "resetDailyCounters";
    }
  }

  /**
   * DTDL {@code setMaxChargeCurrent}. Declared, not permitted.
   *
   * @param maxChargeCurrentA requested limit, in amperes, in (0, rated maximum]
   */
  record SetMaxChargeCurrent(double maxChargeCurrentA) implements MpptCommand {
    public SetMaxChargeCurrent {
      double maxChargeCurrent = MpptSpec.SMART_SOLAR_100_30.maxChargeCurrentA();
      if (!Double.isFinite(maxChargeCurrentA)
          || maxChargeCurrentA <= 0.0
          || maxChargeCurrentA > maxChargeCurrent) {
        throw new IllegalArgumentException(
            "maxChargeCurrent must be finite and in (0, "
                + maxChargeCurrent
                + "], was "
                + maxChargeCurrentA);
      }
    }

    @Override
    @JsonIgnore
    public String name() {
      return "setMaxChargeCurrent";
    }
  }
}
