# HA VPN

This module connects both Google HA VPN interfaces to matching DC interfaces using IKEv2.
Each tunnel has its own BGP /30, with the GCP router using the first host address and the
DC peer using the second. Both BGP sessions advertise the workload subnets and accept only
the exact DC prefixes supplied by the operator.
