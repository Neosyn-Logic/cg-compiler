/*
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 *
 * Copyright (c) Neosyn. C⏚ ("C-Ground") is the open-source continuation
 * of the Synflow Cx toolchain, originally developed by Synflow.
 */
package com.neosyn.cg.ide.server;

/**
 * Parameters for the neosyn/simulate request.
 */
public class SimulateParams {

    private String uri;
    private String entityName;  // Optional: specific entity to simulate
    // TRAPS T252: the cycle limit of the run; null = the simulator's default (10 000 000). It was an
    // int defaulting to 10000 that nothing read, so a client's value was silently ignored.
    private Integer maxCycles;
    private boolean generateVcd = true;  // Generate VCD waveform
    // TRAPS T298: wall-clock limit for the simulation process, seconds; null = the default (300), 0 = no limit.
    // The command line sets it from --timeout; VS Code leaves it unset.
    private Integer timeoutSeconds;

    public SimulateParams() {
    }

    public SimulateParams(String uri) {
        this.uri = uri;
    }

    public String getUri() {
        return uri;
    }

    public void setUri(String uri) {
        this.uri = uri;
    }

    public String getEntityName() {
        return entityName;
    }

    public void setEntityName(String entityName) {
        this.entityName = entityName;
    }

    public Integer getMaxCycles() {
        return maxCycles;
    }

    public void setMaxCycles(Integer maxCycles) {
        this.maxCycles = maxCycles;
    }

    public boolean isGenerateVcd() {
        return generateVcd;
    }

    public void setGenerateVcd(boolean generateVcd) {
        this.generateVcd = generateVcd;
    }

    public Integer getTimeoutSeconds() {
        return timeoutSeconds;
    }

    public void setTimeoutSeconds(Integer timeoutSeconds) {
        this.timeoutSeconds = timeoutSeconds;
    }
}
