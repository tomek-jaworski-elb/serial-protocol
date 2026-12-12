/*
 * "Download" control for one photo in the custom/* details modals.
 *
 * The server names the file (Content-Disposition beats <a download="...">): it sanitises
 * baseName and appends the extension of the stored type, so only a base name is sent.
 */

/** Wraps a modal's photo together with a link to its original. */
function photoWithDownload(img, uuid, baseName, label) {
    const link = document.createElement('a');
    link.href = `/custom/image/${encodeURIComponent(uuid)}?download=${encodeURIComponent(baseName)}`;
    link.download = '';
    link.className = 'btn btn-sm btn-outline-secondary';
    link.textContent = 'Download';
    link.setAttribute('aria-label', `Download ${label} in original size`);

    const figure = document.createElement('div');
    figure.className = 'd-inline-flex flex-column align-items-center gap-1';
    figure.append(img, link);
    return figure;
}

/** Surname_Name; these pages render a missing data-* value as the string 'null'. */
function photoBaseName(surname, name) {
    return [surname, name].filter((part) => part && part !== 'null').join('_') || 'photo';
}
