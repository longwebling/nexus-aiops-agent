package com.nexus.aiops.eval.runner;

import com.nexus.aiops.eval.model.EvalModels.ArchitectureVariant;
import com.nexus.aiops.eval.model.EvalModels.EvalCase;
import com.nexus.aiops.eval.model.EvalModels.EvalExecutionOutput;

/**
 * Common abstraction for zero-pollution architecture ablation runners.
 */
public interface ArchitectureEvalRunner {

    ArchitectureVariant variant();

    EvalExecutionOutput execute(EvalCase evalCase);
}
