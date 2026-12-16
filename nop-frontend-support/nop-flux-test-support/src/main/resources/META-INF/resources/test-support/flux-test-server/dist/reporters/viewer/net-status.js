/** R4 unified soft-ground network status tier: 2xx soft pass, 4xx amber
 * (timeout token), 5xx strong fail. One pill language, no solid-blue outlier.
 * Leaf module so the network lane panel and the spec panels can share the tier
 * language without a panel-to-panel import cycle. */
export function netStatusTier(status) {
    if (status >= 500)
        return 'server-error';
    if (status >= 400)
        return 'client-error';
    return 'ok';
}
