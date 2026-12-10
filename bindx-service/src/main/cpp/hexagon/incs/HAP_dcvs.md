
# DCVS Config APIs

Header file: @b HAP_dcvs.h

## DCVS Duty Cycle Helper APIs
DCVS Duty Cycle Helper APIs with usage examples.

### HAP_set_dcvs_v3_duty_cycle

This is the most straightforward and therefore the recommended simplified API to enable DCVS Duty Cycle.

The user has to pass the context (power client identifier to be used in a HAP_power_set call) to this API.
The function calls into HAP_power_set API with the provided context and selects DCVS duty cycle mode via `HAP_power_set_DCVS_v3` request type.
The user optionally can provide max_active_time and periodicity. The DCVS algorithm selects appropriate operating levels to keep the activity time within the provided
maximum allowed time and uses periodicity as a hint while predicting activity.

The user does not need to specify any clock corners. Instead, the DCVS algorithm will select the appropriate clock corner with the best performance-power tradeoff that keeps the active time under the maximum value provided by the user for a given period.

The example below demonstrates the usage of HAP_set_dcvs_v3_duty_cycle API.

@code
    /*
     * Enabling DCVS Duty Cycle with 10ms max_active_time and 33ms periodicity
     */
    HAP_set_dcvs_v3_duty_cycle(context, 10, 33);
@endcode

Here DCVS Duty cycle starts with NOM as active corner and LOW SVS (SVS2) corner for idle cycle. Then, if the DCVS algorithm observes an active time longer than 10 ms (the user-defined max active time), it will increase the clock to the next level, NOM PLUS, to try bringing the active time under 10ms.

![screenshot](../../images/HAP_set_dcvs_v3_duty_cycle.png)

### HAP_set_dcvs_v3_duty_cycle_params

This API is useful in setting the max_active_time and periodicity in an existing DCVS request structure.

The user can set the DCVS params as per application requirement in DCVS request structure with request type set to `HAP_power_set_DCVS_v3` and pass it as an argument to this function.

This API allows the user to set the maximum active time and period values used by the DCVS algorithm. After invoking this function, the user will have to call HAP_power_set() using the same request structure.

@code
    HAP_power_request_t request;
    request.type = HAP_power_set_DCVS_v3;
    /*
     * Selecting Duty Cycle mode with DCVS enabled
     */
    request.dcvs_v3.set_dcvs_enable = TRUE;
    request.dcvs_v3.dcvs_enable = TRUE;
    request.dcvs_v3.dcvs_option = HAP_DCVS_V2_DUTY_CYCLE_MODE;
    /*
     * Setting TURBO PLUS as Max corner, NOM PLUS as Target corner
     * and LOW SVS as Min corner
     */
    request.dcvs_v3.set_core_params = TRUE;
    request.dcvs_v3.core_params.min_corner = HAP_DCVS_VCORNER_SVS2;
    request.dcvs_v3.core_params.max_corner = HAP_DCVS_VCORNER_TURBO_PLUS;
    request.dcvs_v3.core_params.target_corner = HAP_DCVS_VCORNER_NOM_PLUS;
    request.dcvs_v3.set_bus_params = TRUE;
    request.dcvs_v3.bus_params.min_corner = HAP_DCVS_VCORNER_SVS2;
    request.dcvs_v3.bus_params.max_corner = HAP_DCVS_VCORNER_TURBO_PLUS;
    request.dcvs_v3.bus_params.target_corner = HAP_DCVS_VCORNER_NOM_PLUS;
    /*
     * Setting 20ms max_active_time and 33ms periodicity
     */
    HAP_set_dcvs_v3_duty_cycle_params(&request, 20, 33);
    HAP_power_set(context, &request);
@endcode

Here DCVS duty cycle apply LOW SVS (SVS2) for idle cycle and active cycle corner in the range of Max to Target (TURBO PLUS to NOM PLUS) to maintain the user given max_active_time (20ms).

![screenshot](../../images/HAP_set_dcvs_v3_duty_cycle_params.png)

## DCVS Perf Mode Helper APIs

### HAP_set_dcvs_v3_core_perf_mode

This API helps to select core clock frequency level within target voltage corner.

By default, the highest core clock frequency available at the requested target corner is selected. Using this API, the user can select either the highest (`HAP_DCVS_CLK_PERF_HIGH`) or the lowest (`HAP_DCVS_CLK_PERF_LOW`) core clock frequency at any given target corner. If there is only one core clock frequency available at the requested target corner, both the
high and low settings will select the same.

The user can set the DCVS params as per application requirement in DCVS request structure with request type set to `HAP_power_set_DCVS_v3` and pass the same as an arguement to this function along with perf_mode arguement which specifies the core clock frequency level (`HAP_DCVS_CLK_PERF_HIGH/HAP_DCVS_CLK_PERF_LOW`).

This API sets the user provided perf_mode for core clock in the given request structure. After invoking this function, the user will have to call HAP_power_set() using the same request structure.

@code
    HAP_power_request_t request;
    request.type = HAP_power_set_DCVS_v3;
    /*
     * Setting TURBO as Max corner, NOM as Target corner
     * and LOW SVS as Min corner for core clock
     */
    request.dcvs_v3.set_core_params = TRUE;
    request.dcvs_v3.core_params.min_corner = HAP_DCVS_VCORNER_SVS2;
    request.dcvs_v3.core_params.max_corner = HAP_DCVS_VCORNER_TURBO;
    request.dcvs_v3.core_params.target_corner = HAP_DCVS_VCORNER_NOM;
    /*
     * Setting perf_mode as HAP_DCVS_CLK_PERF_LOW
     */
    HAP_set_dcvs_v3_core_perf_mode(&request, HAP_DCVS_CLK_PERF_LOW);
    HAP_power_set(context, &request);
@endcode

	r.

Note: When expanded perf modes (HAP_DCVS_EXP_VCORNER_PERFMODE_SUPPORT) are available, selections other than HAP_DCVS_CLK_PERF_HIGH and HAP_DCVS_CLK_PERF_LOW are treated as HAP_DCVS_CLK_PERF_LOW when corners from HAP_dcvs_voltage_corner_t enum are used.

### HAP_set_dcvs_v3_bus_perf_mode

This API helps to select bus clock frequency level within target voltage corner.

By default, the highest bus clock frequency available at the requested target corner is selected. Using this API, the user can select either the highest (`HAP_DCVS_CLK_PERF_HIGH`) or the lowest (`HAP_DCVS_CLK_PERF_LOW`) bus clock frequency at any given target corner. If there is only one bus clock frequency available at the requested target corner, both the high and
low settings will select the same.

The user can set the DCVS params as per application requirement in DCVS request structure with request type set to `HAP_power_set_DCVS_v3` and pass the same as an arguement to this function along with perf_mode arguement which specifies the bus clock frequency level (`HAP_DCVS_CLK_PERF_HIGH/HAP_DCVS_CLK_PERF_LOW`).

This API sets the user provided perf_mode for bus clock in the given request structure. After invoking this function, the user will have to call HAP_power_set() using the same request structure.

@code
    HAP_power_request_t request;
    request.type = HAP_power_set_DCVS_v3;
    /*
     * Setting TURBO PLUS as Max corner, TURBO as Target corner
     * and LOW SVS as Min corner for bus clock
     */
    request.dcvs_v3.set_bus_params = TRUE;
    request.dcvs_v3.bus_params.min_corner = HAP_DCVS_VCORNER_SVS2;
    request.dcvs_v3.bus_params.max_corner = HAP_DCVS_VCORNER_TURBO_PLUS;
    request.dcvs_v3.bus_params.target_corner = HAP_DCVS_VCORNER_TURBO;
    /*
     * Setting perf_mode as HAP_DCVS_CLK_PERF_LOW
     */
    HAP_set_dcvs_v3_bus_perf_mode(&request, HAP_DCVS_CLK_PERF_LOW);
    HAP_power_set(context, &request);
@endcode

Here DCVS will vote for minimum available bus clock frequency at TURBO target corner.

Note: When expanded perf modes (HAP_DCVS_EXP_VCORNER_PERFMODE_SUPPORT) are available, selections other than HAP_DCVS_CLK_PERF_HIGH and HAP_DCVS_CLK_PERF_LOW are treated as HAP_DCVS_CLK_PERF_LOW when corners from HAP_dcvs_voltage_corner_t enum are used.

### HAP_set_ddr_perf_mode
This API enables clients of HAP_power_set to vote for DDR performance mode.

By default, the DDR perf mode is disabled. Using this API, the user can enable the DDR performance mode.

The user can set the DCVS params as per application requirement in DCVS request structure with request type set to `HAP_power_set_DCVS_v3` and pass the same as an arguement to this function along with perf_mode arguement which specifies the ddr perf mode enable(1)/disable(0).

API is supported starting with V79 QDSP6 architecture, AEE_EVERSIONNOTSUPPORT error (can be safely ignored) is returned by the API when not supported.

@code
    HAP_power_request_t request;
	int result;
    request.type = HAP_power_set_DCVS_v3;
    /*
     * Setting TURBO PLUS as Max corner, TURBO as Target corner
     * and LOW SVS as Min corner for bus clock
     */
    request.dcvs_v3.set_bus_params = TRUE;
    request.dcvs_v3.bus_params.min_corner = HAP_DCVS_VCORNER_SVS2;
    request.dcvs_v3.bus_params.max_corner = HAP_DCVS_VCORNER_TURBO_PLUS;
    request.dcvs_v3.bus_params.target_corner = HAP_DCVS_VCORNER_TURBO;
    /*
     * Enable the DDR perf mode by sending value 1.
     */
	result = HAP_set_ddr_perf_mode(&request, ddrPerf);
	if (0 != result)
	{
		/* Handle the error. */
	}
    HAP_power_set(context, &request);
@endcode

## DCVS Protected Bus Voltage Corners Helper API

### HAP_set_dcvs_v3_protected_bus_corners

On chipsets supporting bus corners above `HAP_DCVS_VCORNER_TURBO_PLUS`, to optimize residency at these corners, target corner requests for bus are capped to `HAP_DCVS_VCORNER_TURBO_PLUS` by default.
Any request beyond `HAP_DCVS_VCORNER_TURBO_PLUS` (including `HAP_DCVS_VCORNER_MAX`) will be set to `HAP_DCVS_VCORNER_TURBO_PLUS`.

This API enables clients of HAP_power_set to override this protection when voting explicitly for bus corners above `HAP_DCVS_VCORNER_TURBO_PLUS` in necessary use cases.

Note:
This API is supported starting with V79 QDSP6 architecture, `AEE_EVERSIONNOTSUPPORT` error (can be safely ignored) is returned by the API when not supported.
Request type should be set to `HAP_power_set_DCVS_v3`.

@code
    HAP_power_request_t request;
	int result;
    request.type = HAP_power_set_DCVS_v3;
    /*
     * Fill the bus params as required
     */
    request.dcvs_v3.set_bus_params = TRUE;
    request.dcvs_v3.bus_params.min_corner = HAP_DCVS_VCORNER_SVS2;
    request.dcvs_v3.bus_params.max_corner = HAP_DCVS_VCORNER_TURBO_L5;
    request.dcvs_v3.bus_params.target_corner = HAP_DCVS_VCORNER_TURBO_L5;

    /*
     *	Enabling the protected bus corner
     */
    result = HAP_set_dcvs_v3_protected_bus_corners(&request, TRUE);
	if (result != 0) {
		/* handle error */
	} else {
    	HAP_power_set(context, &request);
	}
@endcode

## DCVS Config APIs

### HAP_dcvs_config

#### Overview

`HAP_dcvs_config()` is a wrapper API used to configure different DCVS features and query the capability for same. It initializes version/size fields in the `HAP_dcvs_request_t` structure for the selected request type to maintain the backward compatibility.
Returns `AEE_EVERSIONNOTSUPPORT` on the targets where `HAP_dcvs_config()` API is not supported.

#### Parameters
**context:** User context, which may be used depending on the request type.

**request:** Pointer to a HAP_dcvs_request_t structure that specifies the DCVS operation.

The type field of this structure selects the request subtype. For each type, corresponding sub-structures inside HAP_dcvs_request_t are used.

<table>
<tr><th>**Request Type**<th>**Description**<th>**Corresponding sub-structures**
<tr><td>`HAP_DCVS_CAPABILITY_QUERY`<td>Provides the DCVS Capability Information. Context is not required(NULL).<td>`HAP_dcvs_capability_t`
<tr><td>`HAP_DCVS_SET_EXP_VCORNERS`<td>Configure expanded voltage corners for core, bus, CENG. Context must be a valid HAP_power_request_t context.<td>`HAP_dcvs_exp_vcorner_t`
<tr><td>`HAP_DCVS_NOTIFY_REG`<td>Unsupported request type.<td>Support for this feature will be added in [HAP_power.h](../../doxygen/HAP_power/index.html)
<tr><td>`HAP_DCVS_NOTIFY_EVENT`<td>Unsupported request type.<td>Support for this feature will be added in  [HAP_power.h](../../doxygen/HAP_power/index.html)
<tr><td>`HAP_DCVS_SET_BUS_SYS_STATE`<td>Unsupported request type.<td>Support for this feature will be added in  [HAP_power.h](../../doxygen/HAP_power/index.html)
<tr><td>`HAP_DCVS_SET_HMX_PERF_MODE`<td>To set expanded perf mode value under hmx_v2 payload of the provided HAP_power_request_t request structure. Context must be a valid HAP_power_request_t context.<td>`HAP_dcvs_exp_perf_mode_t`
<tr><td>`HAP_DCVS_SET_CENG_PERF_MODE`<td>To set expanded perf mode value under ceng_bus payload of the provided HAP_power_request_t request structure. Context must be a valid HAP_power_request_t context.<td>`HAP_dcvs_exp_perf_mode_t`
</table>

**Return Values**
<table>
<tr><th>**Error Code**<th>**Description**
<tr><td>`AEE_SUCCESS`<td>Operation completed successfully.
<tr><td>`AEE_EVERSIONNOTSUPPORT`<td>DCVS configuration API is not supported on this target.
<tr><td>`AEE_ENULLCONTEXT`<td>Request is NULL.
<tr><td>`AEE_EBADPARM`<td>Parameters inside request are invalid.
<tr><td>`AEE_ENOTYPE`<td>Requested feature type is not available in supported features.
</table>

Other nonzero error codes may be returned by the underlying sysmon_dcvs_config() implementation in case of target-specific failures.

**Usage Notes**

Always initialize HAP_dcvs_request_t to zero before use (e.g., memset) and then populate only the relevant union member for the selected type.
Do not manually set version and size for the sub-structures; the wrapper does this for you.
Ensure context is a valid HAP power context (In the features where it is required).

#### HAP_DCVS_CAPABILITY_QUERY: Query DCVS Capabilities

@code

	HAP_dcvs_request_t dcvs_req;
	memset(&dcvs_req, 0, sizeof(req));

	dcvs_req.type = HAP_DCVS_CAPABILITY_QUERY;

	result = HAP_dcvs_config(NULL, &dcvs_req);
	if (result != 0) {
		/* handle error */
	}
	else
	{
		/* Check feature support for EXP Corner */
		if(dcvs_req.capability.capability_info & HAP_DCVS_EXP_VCORNER_PERFMODE_SUPPORT)
		{
			/* Follow the Expanded Corner Usage Steps */
		}
		else
		{
			/* Fallback to legacy implementation */
		}
		/* Check feature support for CENG and HMX Clock expanded perf mode */
		if(dcvs_req.capability.capability_info & HAP_DCVS_EXP_PERFMODE_SUPPORT_FOR_CENG_HMX)
		{
			/* Follow the Expanded Perf mode Usage Steps */
		}
		else
		{
			/* Fallback to legacy implementation */
		}
	}

	/* On success, dcvs_req.capability.capability_info will be populated supported features */
@endcode

#### HAP_DCVS_SET_EXP_VCORNERS: Configure Expanded Voltage Corners.
Configure expanded voltage corners for core, bus and ceng using HAP_dcvs_exp_vcorner_t via HAP_dcvs_config with request type set to `HAP_DCVS_SET_EXP_VCORNERS`.
1. Requirement: Use Expanded Voltage Corners for Core and Bus Configuration.
@code
    HAP_power_request_t hap_request;
	HAP_dcvs_request_t dcvs_req;

	memset(&hap_request, 0, sizeof(HAP_power_request_t)); /*Important to clear the structure if only selected fields are updated.*/
	memset(&dcvs_req, 0, sizeof(dcvs_req));

	hap_request.type = HAP_power_set_DCVS_v3;

	/*
	 * For HAP_DCVS_SET_EXP_VCORNERS:
	 *  - context must be a valid HAP_power_request_t pointer
	 *  - context must not be NULL
	 */
	dcvs_req.type = HAP_DCVS_SET_EXP_VCORNERS;

	/* Core voltage corners */
	dcvs_req.exp_vcorners.set_core_vcorner          = 1;
	dcvs_req.exp_vcorners.core_params.min_corner    = HAP_DCVS_EXP_VCORNER_SVS;
	dcvs_req.exp_vcorners.core_params.max_corner    = HAP_DCVS_EXP_VCORNER_TUR;
	dcvs_req.exp_vcorners.core_params.target_corner = HAP_DCVS_EXP_VCORNER_NOM_L0;

	/* Bus voltage corners */
	dcvs_req.exp_vcorners.set_bus_vcorner           = 1;
	dcvs_req.exp_vcorners.bus_params.min_corner     = HAP_DCVS_EXP_VCORNER_NOM_L1;
	dcvs_req.exp_vcorners.bus_params.max_corner     = HAP_DCVS_EXP_VCORNER_TUR_L3;
	dcvs_req.exp_vcorners.bus_params.target_corner  = HAP_DCVS_EXP_VCORNER_TUR;

	result = HAP_dcvs_config((void *)&hap_request, &dcvs_req);

	if ((result == AEE_EVERSIONNOTSUPPORT)  || ( result == AEE_ENOTYPE)) {
		/* Fallback to Legacy Implementation */
		hap_request.dcvs_v3.set_core_params = TRUE;
		hap_request.dcvs_v3.core_params.min_corner = HAP_DCVS_VCORNER_SVS;
		hap_request.dcvs_v3.core_params.max_corner = HAP_DCVS_VCORNER_TURBO;
		hap_request.dcvs_v3.core_params.target_corner = HAP_DCVS_VCORNER_NOM;
		hap_request.dcvs_v3.set_bus_params = TRUE;
		hap_request.dcvs_v3.bus_params.min_corner = HAP_DCVS_VCORNER_NOM_PLUS;
		hap_request.dcvs_v3.bus_params.max_corner = HAP_DCVS_VCORNER_TURBO_L3;
		hap_request.dcvs_v3.bus_params.target_corner = HAP_DCVS_VCORNER_TURBO;
	}
	else {
		/* Hanlde the errors */
	}
	/*
	 * Note:
	 * You may configure additional power requirements in hap_request (other than
	 * voltage corners) either before or after calling HAP_dcvs_config().
	 * The order is not mandatory—HAP_dcvs_config() updates only the
	 * min/target/max corner fields and preserves any other fields already set
	 * in hap_request.
	 *
	 * All additional parameters must be finalized in hap_request before invoking
	 * HAP_power_set().
	 *
	 * Additional requirements (example):
	 * Core/Bus performance mode can also be configured in hap_request using
	 * HAP_set_dcvs_v3_core_perf_mode() and HAP_set_dcvs_v3_bus_perf_mode().
	 */

	HAP_power_set(context, &hap_request);
@endcode
2. Requirement: Use Expanded Voltage Corners for CENG Configuration.
@code
	HAP_power_request_t hap_request;
	HAP_dcvs_request_t dcvs_req;

	memset(&hap_request, 0, sizeof(HAP_power_request_t)); //Important to clear the structure if only selected fields are updated.
	memset(&dcvs_req, 0, sizeof(dcvs_req));

	hap_request.type =  HAP_power_set_CENG_bus;

	/*
	 * For HAP_DCVS_SET_EXP_VCORNERS:
	 *  - context must be a valid HAP_power_request_t pointer
	 *  - context must not be NULL
	 */
	dcvs_req.type = HAP_DCVS_SET_EXP_VCORNERS;

	/* CENG voltage corners */
	dcvs_req.exp_vcorners.set_ceng_vcorner          = 1;
	dcvs_req.exp_vcorners.ceng_params.min_corner    = HAP_DCVS_EXP_VCORNER_SVS;
	dcvs_req.exp_vcorners.ceng_params.max_corner    = HAP_DCVS_EXP_VCORNER_TUR;
	dcvs_req.exp_vcorners.ceng_params.target_corner = HAP_DCVS_EXP_VCORNER_NOM_L0;

	result = HAP_dcvs_config((void *)&hap_request, &dcvs_req);

	if ((result == AEE_EVERSIONNOTSUPPORT)  || ( result == AEE_ENOTYPE)) {
		/* Fallback to Legacy Implementation */
		hap_request.ceng_bus.min_corner = HAP_DCVS_VCORNER_SVS;
		hap_request.ceng_bus.max_corner = HAP_DCVS_VCORNER_TURBO;
		hap_request.ceng_bus.target_corner = HAP_DCVS_VCORNER_NOM;
	}
	else {
		/* Hanlde the errors */
	}
	/*
	 * Note:
	 * You may configure additional power requirements in hap_request (other than
	 * voltage corners) either before or after calling HAP_dcvs_config().
	 * The order is not mandatory—HAP_dcvs_config() updates only the
	 * min/target/max corner fields and preserves any other fields already set
	 * in hap_request.
	 *
	 * All additional parameters must be finalized in hap_request before invoking
	 * HAP_power_set().
	 *
	 * Additional requirements (example):
	 * CENG perf mode can also be configured in hap_request.
	 */
	HAP_power_set(context, &request);
@endcode
3. Requirement: Use Expanded Voltage Corners for Core and Legacy Corners for Bus.
@code
    HAP_power_request_t hap_request;
	HAP_dcvs_request_t dcvs_req;

	memset(&hap_request, 0, sizeof(HAP_power_request_t)); //Important to clear the structure if only selected fields are updated.
	memset(&dcvs_req, 0, sizeof(dcvs_req));

	hap_request.type = HAP_power_set_DCVS_v3;

	/*
	 * For HAP_DCVS_SET_EXP_VCORNERS:
	 *  - context must be a valid HAP_power_request_t pointer
	 *  - context must not be NULL
	 */
	dcvs_req.type = HAP_DCVS_SET_EXP_VCORNERS;

	/* Core voltage corners */
	dcvs_req.exp_vcorners.set_core_vcorner          = 1;
	dcvs_req.exp_vcorners.core_params.min_corner    = HAP_DCVS_EXP_VCORNER_SVS;
	dcvs_req.exp_vcorners.core_params.max_corner    = HAP_DCVS_EXP_VCORNER_TUR;
	dcvs_req.exp_vcorners.core_params.target_corner = HAP_DCVS_EXP_VCORNER_NOM_L0;

	result = HAP_dcvs_config((void *)&hap_request, &dcvs_req);

	if ((result == AEE_EVERSIONNOTSUPPORT)  || ( result == AEE_ENOTYPE)) {
		/* Fallback to Legacy Implementation */
		hap_request.dcvs_v3.set_core_params = TRUE;
		hap_request.dcvs_v3.core_params.min_corner = HAP_DCVS_VCORNER_SVS;
		hap_request.dcvs_v3.core_params.max_corner = HAP_DCVS_VCORNER_TURBO;
		hap_request.dcvs_v3.core_params.target_corner = HAP_DCVS_VCORNER_NOM;
	}
	else {
		/* Hanlde the errors */
	}

	hap_request.dcvs_v3.set_bus_params = TRUE;
	hap_request.dcvs_v3.bus_params.min_corner = HAP_DCVS_VCORNER_NOM_PLUS;
	hap_request.dcvs_v3.bus_params.max_corner = HAP_DCVS_VCORNER_TURBO_L3;
	hap_request.dcvs_v3.bus_params.target_corner = HAP_DCVS_VCORNER_TURBO;

	HAP_power_set(context, &hap_request);
@endcode

4. Requirement: Invalid expanded corner values (expect AEE_EBADPARM).
@code

	HAP_power_request_t hap_request;
	HAP_dcvs_request_t  dcvs_req;
	int result;

	memset(&hap_request, 0, sizeof(HAP_power_request_t));
	memset(&dcvs_req,    0, sizeof(HAP_dcvs_request_t));

	hap_request.type = HAP_power_set_DCVS_v3;

	/* Configure Expanded Voltage Corners */
	dcvs_req.type = HAP_DCVS_SET_EXP_VCORNERS;

	/* Core voltage corners (intentionally invalid target_corner) */
	dcvs_req.exp_vcorners.set_core_vcorner          = 1;
	dcvs_req.exp_vcorners.core_params.min_corner    = HAP_DCVS_EXP_VCORNER_SVS;
	dcvs_req.exp_vcorners.core_params.max_corner    = HAP_DCVS_EXP_VCORNER_TUR;
	/*
	 * Invalid target_corner:
	 *  - Example uses a value outside the expanded-corner boundary.
	 *  - Per validation notes, values > HAP_DCVS_EXP_VCORNER_MAX must return AEE_EBADPARM.
	 */
	dcvs_req.exp_vcorners.core_params.target_corner = 0x1FFFF; /* invalid */

	/* Bus corners can be left unchanged or set valid; core invalid is enough to fail */
	dcvs_req.exp_vcorners.set_bus_vcorner           = 1;
	dcvs_req.exp_vcorners.bus_params.min_corner     = HAP_DCVS_EXP_VCORNER_NOM_L1;
	dcvs_req.exp_vcorners.bus_params.max_corner     = HAP_DCVS_EXP_VCORNER_TUR_L3;
	dcvs_req.exp_vcorners.bus_params.target_corner  = HAP_DCVS_EXP_VCORNER_TUR;

	result = HAP_dcvs_config((void *)&hap_request, &dcvs_req);

	if (result == AEE_EBADPARM) {
		/* Invalid parameters: fix corner values and retry */
		/* (Do not call HAP_power_set() with invalid/failed configuration) */
	} else if ((result == AEE_EVERSIONNOTSUPPORT) || (result == AEE_ENOTYPE)) {
		/* Fallback to legacy implementation */
	} else if (result == AEE_SUCCESS) {
		/* Proceed with power vote */
		HAP_power_set(context, &hap_request);
	} else {
		/* Handle other errors */
	}
@endcode

#### HAP_DCVS_SET_CENG_PERF_MODE: Configure Expanded Perf mode for CENG Clock.
Configure expanded perf mode for ceng clock using HAP_dcvs_exp_perf_mode_t via HAP_dcvs_config with request type set to `HAP_DCVS_SET_CENG_PERF_MODE`.
1. Requirement: Use Expanded Perf mode for CENG Clock.
@code

	HAP_power_request_t hap_request;
	HAP_dcvs_request_t  dcvs_req;

	memset(&hap_request, 0, sizeof(HAP_power_request_t));  /* Clear structure when only selected fields are updated. */

	/* CENG bus voting request (legacy fields used for fallback paths). */
	hap_request.type = HAP_power_set_CENG_bus;

	/* -------------------------------------------------------------------------
	 * Configure CENG perf-mode (expanded perf-mode) via HAP_dcvs_config(), if supported.
	 *
	 * Note:
	 * - The request updates only the perf-mode related field(s) in hap_request.
	 * - Other fields in hap_request can be populated either before or after this call.
	 * - All desired fields must be finalized before calling HAP_power_set().
	 * ------------------------------------------------------------------------- */
	/*
	 * For HAP_DCVS_SET_CENG_PERF_MODE:
	 *  - context must point to a valid HAP_power_request_t structure
	 *  - context must not be NULL
	 *  - only perf-mode field(s) are expected to be updated; other hap_request fields are preserved
	 */
	memset(&dcvs_req, 0, sizeof(HAP_dcvs_request_t));
	dcvs_req.type = HAP_DCVS_SET_CENG_PERF_MODE;

	/* CENG perf mode: select an intermediate frequency level within the target corner. */
	dcvs_req.ceng_perf_mode.perf_mode = HAP_DCVS_CLK_PERF_HIGH_D2;

	result = HAP_dcvs_config((void *)&hap_request, &dcvs_req);

	if ((result == AEE_EVERSIONNOTSUPPORT) || (result == AEE_ENOTYPE)) {
		/* Fallback: use legacy perf mode (coarse high/low). */
		hap_request.ceng_bus.perf_mode = HAP_CLK_PERF_LOW;
	} else if (result != AEE_SUCCESS) {
		/* Handle other errors (e.g., AEE_EBADPARM). */
	}

	/* -------------------------------------------------------------------------
	 * Configure CENG expanded voltage corners via HAP_dcvs_config(), if supported.
	 *
	 * For HAP_DCVS_SET_EXP_VCORNERS:
	 *  - context must be a valid HAP_power_request_t pointer
	 *  - context must not be NULL
	 * ------------------------------------------------------------------------- */
	memset(&dcvs_req, 0, sizeof(HAP_dcvs_request_t));
	dcvs_req.type = HAP_DCVS_SET_EXP_VCORNERS; /* Expanded corners configuration requires non-NULL HAP_power_request_t context. */  /*  */

	/* CENG voltage corners */
	dcvs_req.exp_vcorners.set_ceng_vcorner          = 1;
	dcvs_req.exp_vcorners.ceng_params.min_corner    = HAP_DCVS_EXP_VCORNER_SVS;
	dcvs_req.exp_vcorners.ceng_params.max_corner    = HAP_DCVS_EXP_VCORNER_TUR;
	dcvs_req.exp_vcorners.ceng_params.target_corner = HAP_DCVS_EXP_VCORNER_NOM_L0;

	result = HAP_dcvs_config((void *)&hap_request, &dcvs_req);

	if ((result == AEE_EVERSIONNOTSUPPORT) || (result == AEE_ENOTYPE)) {
		/* Fallback: populate legacy corner fields. */
		hap_request.ceng_bus.min_corner    = HAP_DCVS_VCORNER_SVS;
		hap_request.ceng_bus.max_corner    = HAP_DCVS_VCORNER_TURBO;
		hap_request.ceng_bus.target_corner = HAP_DCVS_VCORNER_NOM;
	} else if (result != AEE_SUCCESS) {
		/* Handle other errors (e.g., AEE_EBADPARM). */
	}

	/*
	 * Note:
	 * You may configure additional power requirements in hap_request
	 * either before or after calling HAP_dcvs_config().
	 * The order is not mandatory—HAP_dcvs_config() updates only the relevant
	 * fields for the selected request type and preserves other fields already set
	 * in hap_request.
	 *
	 * All parameters must be finalized in hap_request before invoking HAP_power_set().
	 */
	HAP_power_set(context, &hap_request);
@endcode

Note: When expanded perf modes (HAP_DCVS_EXP_VCORNER_PERFMODE_SUPPORT) are available, selections other than HAP_DCVS_CLK_PERF_HIGH and HAP_DCVS_CLK_PERF_LOW are treated as HAP_DCVS_CLK_PERF_LOW when corners from HAP_dcvs_voltage_corner_t enum are used.


#### HAP_DCVS_SET_HMX_PERF_MODE: Configure Expanded Perf mode for HMX Clock.
Configure expanded perf mode for HMX Clock using HAP_dcvs_exp_perf_mode_t via HAP_dcvs_config with request type set to `HAP_DCVS_SET_HMX_PERF_MODE`.

1. Requirement: Use Expanded perf mode for HMX Clock.
@code

	HAP_power_request_t hap_request;
	HAP_dcvs_request_t  dcvs_req;

	/* Clear structure when only selected fields are updated. */
	memset(&hap_request, 0, sizeof(HAP_power_request_t));

	/* HMX voting request (HMX v2 payload; used for both direct programming and fallback). */
	hap_request.type = HAP_power_set_HMX_v2;

	/* -------------------------------------------------------------------------
	 * Configure HMX perf-mode using DCVS helper path (via HAP_dcvs_config), if supported.
	 *
	 * Note:
	 * - The request updates only the perf-mode related field(s) in hap_request.
	 * - Other fields in hap_request can be populated either before or after this call.
	 * - All desired fields must be finalized before calling HAP_power_set().
	 * ------------------------------------------------------------------------- */
	memset(&dcvs_req, 0, sizeof(HAP_dcvs_request_t));
	dcvs_req.type = HAP_DCVS_SET_HMX_PERF_MODE;

	/* HMX perf mode: select an intermediate frequency level within the target corner. */
	dcvs_req.hmx_perf_mode.perf_mode = HAP_DCVS_CLK_PERF_HIGH_D3;

	result = HAP_dcvs_config((void *)&hap_request, &dcvs_req);

	if ((result == AEE_EVERSIONNOTSUPPORT) || (result == AEE_ENOTYPE)) {
		/* Fallback: use legacy coarse perf mode (HIGH/LOW) in the HMX v2 payload. */
		hap_request.hmx_v2.perf_mode = HAP_CLK_PERF_LOW;
	} else if (result != AEE_SUCCESS) {
		/* Handle other errors (e.g., AEE_EBADPARM). */
	}

	/* -------------------------------------------------------------------------
	 * Populate HMX v2 payload for explicit corner voting (no default clock).
	 * ------------------------------------------------------------------------- */

	/* Example: Explicit corner votes (no default clock). */
	hap_request.hmx_v2.set_clock            = TRUE;
	hap_request.hmx_v2.min_corner    = HAP_DCVS_EXP_VCORNER_SVS;
	hap_request.hmx_v2.target_corner = HAP_DCVS_EXP_VCORNER_NOM;
	hap_request.hmx_v2.max_corner    = HAP_DCVS_EXP_VCORNER_TUR;

	/*
	 * Note:
	 * You may configure additional power requirements in hap_request either before
	 * or after calling HAP_dcvs_config() (when using helper/config APIs).
	 * The order is not mandatory—ensure all required fields are finalized in
	 * hap_request before invoking HAP_power_set().
	 */
	HAP_power_set(context, &hap_request);
@endcode
