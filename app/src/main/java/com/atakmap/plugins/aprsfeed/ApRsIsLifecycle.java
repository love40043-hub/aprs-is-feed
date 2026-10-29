package com.atakmap.plugins.aprsfeed;

import com.atak.plugins.impl.AbstractPlugin;
import com.atak.plugins.impl.PluginContextProvider;
import gov.tak.api.plugin.IServiceController;

/**
 * APRS-IS Feed plugin lifecycle — registered by {@code assets/plugin.xml}.
 */
public class ApRsIsLifecycle extends AbstractPlugin {

    public ApRsIsLifecycle(IServiceController serviceController) {
        super(serviceController,
                new ApRsIsTool(serviceController.getService(
                        PluginContextProvider.class).getPluginContext()),
                new ApRsIsMapComponent());
    }
}
