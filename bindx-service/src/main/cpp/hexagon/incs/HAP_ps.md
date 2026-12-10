# Introduction {#intro}

These APIs allow a user to perform the following actions:
* Manage the dynamic list of processes running on the current DSP
* Send a wakeup call to the CPU in order to decrease its response time upon returning from a FastRPC call
* Enquire about the thread priority ceiling for the current process


## API Overview {#api-overview}

The HAP_ps.h APIs include the following functions:

* ::HAP_get_process_list

* ::HAP_add_to_process_list

* ::HAP_remove_from_process_list

* ::HAP_set_process_name

* ::HAP_thread_migrate

* ::HAP_send_early_signal

* ::fastrpc_send_early_signal

* ::HAP_get_thread_priority_ceiling

* ::HAP_get_userpd_params

* ::HAP_get_pd_type

* ::HAP_session_request

Header file: @b HAP_ps.h

## Session request api

HAP_session_request supports different session-related requests like:

* HAP_session_get_prio_range : This request returns the exclusive priority range for the current thread's group. The payload for this request
is "HAP_session_excl_prio_range".
  If the request is SUCCESS(0), the payload structure contains the minimum and maximum values of the exclusive priority range.

* HAP_session_get_multidomain_logical_id : This request returns the logical id of the current session which is part of a multidomain context. The payload for this request
is "HAP_session_multidomain_logical_id".
  If the request is SUCCESS(0), the payload structure contains the logical id of current session in the multidomain context.

## Get PD type api

HAP_get_pd_type allows the user to retrieve the PD type of the spawned process. The returned PD type will be of enum process_type.
If the request is SUCCESS(0), the output of the function will be stored in the parameter pd_type.
For example: If the user is running on both signed and unsigned PD, but wants to open a particular object only on signed PD, then the user can query the PD type using
this function and check for "pd_type == DYNAMIC_SIGNED_PD".