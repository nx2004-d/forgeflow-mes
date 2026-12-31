// The established manual workflow is the baseline. Photo assistance is an opt-in extension.
export const progressImagesEnabled = import.meta.env.VITE_ENABLE_PROGRESS_IMAGES === 'true'
export const batchProgressEnabled = import.meta.env.VITE_ENABLE_BATCH_PROGRESS === 'true'
const generalStageHandoff = import.meta.env.VITE_ENABLE_STAGE_HANDOFF === 'true'
export const stageHandoffTrial = !generalStageHandoff && import.meta.env.VITE_ENABLE_STAGE_HANDOFF_TRIAL === 'true'
export const stageHandoffEnabled = generalStageHandoff || stageHandoffTrial
export const stageHandoffBase = generalStageHandoff ? '/mes/stage-handoffs' : '/mes/flow-trial'
export const stageHandoffEndpoint = `${stageHandoffBase}/orders`

export const platingMobileEnabled = import.meta.env.VITE_ENABLE_PLATING_MOBILE === 'true'
// The production landing page can use the standard queue while batch handoff remains enabled.
export const platingMobileHomeEnabled = platingMobileEnabled && import.meta.env.VITE_ENABLE_PLATING_MOBILE_HOME !== 'false'
